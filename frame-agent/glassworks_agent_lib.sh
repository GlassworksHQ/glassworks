# glassworks_agent_lib.sh: shared POSIX/mksh core library for Glassworks frame agents (frame-agent/README.md,
# docs/frame-agent.md). Sourced by each frame's glassworks_agent.sh; not executed directly.
#
# Provides the hardware-neutral capabilities shared across rooted frames:
#   - common helpers: say, setp, alive, sha256, ipt, gw_prepare_dir, gw_announce_agent
#   - app file hand-off: take_app_file (glassworks_verify --copy/--move, with optional pure-shell fallback)
#   - time-zone: persist.glassworks.timezone -> AlarmManager.setTimeZone (tz_valid, tz_check, tz_start, tz_stop)
#   - hotspot-portal: captive portal DNAT for the setup hotspot, auto-detecting ip6tables nat via
#                     portal_has_nat6 (hex_ip4, hex_ip6, ip4_net, ip6_canon, portal_*)
#   - resource overlays: RRO Magisk module management for hotspot-name and optional extra overlays (ov_apply)
#   - bluetooth-address: publishes the adapter's MAC to $PUB_DIR/bluetooth-address (bt_valid, bt_publish)
#   - USB ADB: allowed computers for Manage's Security page, 7-day timeout disable, optional adb_harden (adb_*)
#
# Configuration variables (set by the frame's glassworks_agent.sh before sourcing or before calling):
#   CONTRACT                 agent contract version (integer, written to sys.glassworks.agent.version)
#   DIR                      root-only state dir (default ${GWA_DIR:-/data/glassworks/agent})
#   PUB_DIR                  root-owned app-readable dir (default ${GWA_PUB:-/data/glassworks-pub})
#   APP_DATA                 kiosk app data dir (e.g. /data/data/<pkg>)
#   BOOT                     boot image sbin dir (default ${GW_BOOT:-${0%/*}})
#   RBUNDLE                  active signed frame bundle dir (default ${GW_BUNDLE:-})
#   SOURCE                   agent source string (default ${GW_SOURCE:-boot})
#   DEV                      non-empty under developer override (default ${GW_DEV:-})
#   VERIFY                   path to glassworks_verify (default ${GWA_VERIFY:-$BOOT/glassworks_verify})
#   APP_FILE_REQUIRE_VERIFY  1 to require glassworks_verify; 0 (default) to allow pure-shell fallback
#   TZ_ADOPT                 1 to adopt an existing non-default zone when unset; 0 (default) otherwise
#   TZ_ADOPT_SKIP            vendor default zone never adopted (e.g. Antarctica/Casey)
#   TZ_OFF_AS_NONE           1 (default): "(off)" -> "none: off"; 0: treat "(off)" as invalid zone id
#   TZ_NONE_MSG              status message when no zone is chosen
#   OV_MOD_ID                Magisk module id for resource overlays (default glassworks_overlays)
#   OV_MOD_NAME              Magisk module display name
#   OV_MOD_DESC              Magisk module description
#   OV_PART_DIR              overlay path inside Magisk module (default system/product/overlay)
#   OV_ENTRIES               space-separated "<apk-file>:<OverlayName>" entries
#   OV_ALLOW_BOOT            1 (default): allow overlay APKs from $BOOT; 0: only $DEV and $RBUNDLE
#   HN_PKG                   hotspot-name overlay package name (empty to skip hotspot-name status)
#   HN_OVERLAY_NAME          directory/APK basename for hotspot-name overlay (default GlassworksHotspotName)
#   OV_FLAT                  1: each overlay is $OV_PART_DIR/<OverlayName>.apk, not <OverlayName>/<OverlayName>.apk
#                            (Android 8.x: zygote's idmap --scan reads only the top level of /vendor/overlay)
#   HN_LIVE_LIST             Android 8.x: zygote's overlays.list (/data/resource-cache/overlays.list), read for
#                            whether the hotspot-name overlay is on instead of `cmd overlay list`
#   ANIM_DST                 boot animation target mounted by the loader (default /system/media/bootanimation.zip)

BOOT=${BOOT:-${GW_BOOT:-${0%/*}}}
DIR=${DIR:-${GWA_DIR:-/data/glassworks/agent}}
PUB_DIR=${PUB_DIR:-${GWA_PUB:-/data/glassworks-pub}}
APP_DATA=${APP_DATA:-${GWA_APP_DATA:-}}
VERIFY=${VERIFY:-${GWA_VERIFY:-$BOOT/glassworks_verify}}
RBUNDLE=${RBUNDLE:-${GW_BUNDLE:-}}
SOURCE=${SOURCE:-${GW_SOURCE:-boot}}
DEV=${DEV:-${GW_DEV:-}}
ANIM_DST=${ANIM_DST:-${GW_ANIM_DST:-/system/media/bootanimation.zip}}
APP_UID=""
TAKE_MTIME=0
APP_FILE_REQUIRE_VERIFY=${APP_FILE_REQUIRE_VERIFY:-0}

# --- common helpers ------------------------------------------------------------------------------
say() { log -t glassworks_agent "$*" 2>/dev/null; }
setp() { # name value: setprop refuses values over 91 bytes (PROP_VALUE_MAX) and keeps the old one
  v_=$2; [ ${#v_} -gt 91 ] && v_="$(printf '%.88s' "$v_")..."
  setprop "$1" "$v_"
}
alive() { [ -n "$1" ] && kill -0 "$1" 2>/dev/null; }
sha256() { set -- $(sha256sum "$1" 2>/dev/null); echo "$1"; }
ipt() { f_=$1; shift; if [ "$f_" = 6 ]; then ip6tables -w 5 "$@"; else iptables -w 5 "$@"; fi; }

gw_pub_label() { # SELinux Enforcing Android 10+: system_file is readable by untrusted_app and unwritable by it
  chcon u:object_r:system_file:s0 "$@" 2>/dev/null || true
}

gw_prepare_dir() { # ensures root-only state dir $DIR (and its parent) exists, and relabels $PUB_DIR for apps
  for d_ in "${DIR%/*}" "$DIR"; do
    [ -L "$d_" ] && rm -f "$d_"
    [ -d "$d_" ] || mkdir -p "$d_"
    chown root:root "$d_" 2>/dev/null; chmod 700 "$d_" 2>/dev/null
  done
  if [ -d "$PUB_DIR" ] && [ ! -L "$PUB_DIR" ]; then
    gw_pub_label "$PUB_DIR"
    for f_ in "$PUB_DIR"/*; do
      [ -f "$f_" ] && [ ! -L "$f_" ] && gw_pub_label "$f_"
    done
  fi
}

# Resolves this boot's Magisk tmpfs path once at agent startup (works when BOOT=/dev/glassworks_boot
# on NSPanel 120). Tries up to four candidate paths with a 1 s timeout each, falling back to $BOOT.
gw_magisk_path() {
  mp_=""
  for mb_ in "$BOOT/magisk" magisk /debug_ramdisk/magisk /sbin/magisk; do
    case "$mb_" in
      /*) [ -x "$mb_" ] || continue ;;
      *) command -v "$mb_" >/dev/null 2>&1 || continue ;;
    esac
    if [ -x "${OV_MAGISK_BB:-}" ]; then
      mp_=$("$OV_MAGISK_BB" timeout -s KILL 1 "$mb_" --path 2>/dev/null)
    else
      mp_=$(timeout 1 "$mb_" --path 2>/dev/null)
    fi
    [ -n "$mp_" ] && break
    mp_=""
  done
  if [ -z "$mp_" ] && [ -n "${BOOT:-}" ]; then mp_=$BOOT; fi
  mp_=${mp_%/}
  case "$mp_" in /*) printf '%s\n' "$mp_" ;; esac
}

gw_announce_agent() { # publishes the running agent's contract version and source
  GW_POWERCTL_START=$(getprop sys.powerctl 2>/dev/null)
  GW_MAGISK_PATH=$(gw_magisk_path)
  trap gw_agent_term TERM
  setprop sys.glassworks.agent.version "$CONTRACT"
  setp sys.glassworks.agent.source "$SOURCE"
  # A separate capability: a new app can run on an old bundle (or an old boot verifier).
  updater_=$BOOT/glassworks_update.sh
  [ -n "$RBUNDLE" ] && updater_=$RBUNDLE/services/update.sh
  [ -n "$DEV" ] && updater_=${0%/*}/update.sh
  GW_OPTIMIZE=""
  if [ -x "$VERIFY" ] && grep -q '^optimize_installed()' "$updater_" 2>/dev/null; then GW_OPTIMIZE=1; fi
  # Old boot agents still publish their own source on loader fallback.
  setp sys.glassworks.optimize.version "${GW_OPTIMIZE:+1:$SOURCE}"
}

# --- files the app hands over --------------------------------------------------------------------
# take_app_file <path relative to files/> <N|max:N> <dest> [move]: copies a file the kiosk wrote into a
# root-only place. Uses glassworks_verify --copy/--move (an openat(O_NOFOLLOW) walk, O_NONBLOCK fd checks,
# exact byte copy) when present; when absent and APP_FILE_REQUIRE_VERIFY=0, checks every path component is
# not a symlink and is owned by APP_UID, regular, 1 link, and within the size limit. Returns 1 quietly when
# absent, 2 with WHY when refused; sets TAKE_MTIME.
take_app_file() {
  [ -n "$APP_UID" ] || APP_UID=$(stat -c %u "$APP_DATA" 2>/dev/null)
  case "$APP_UID" in ''|*[!0-9]*) WHY="kiosk not installed"; return 2 ;; esac
  [ "$APP_UID" -ge 10000 ] || { WHY="kiosk data dir has a system owner"; return 2; }
  rm -f "$3"
  if [ -x "$VERIFY" ]; then
    o_=$("$VERIFY" "--${4:-copy}" "$APP_DATA" "files/$1" "$APP_UID" "$2" "$3" 2>&1); r_=$?
    case $r_ in
      0) set -- $o_; TAKE_MTIME=${2:-0}; return 0 ;;
      3) return 1 ;;
      4) o_=${o_#*_verify: }; WHY="${1##*/} refused: ${o_%%: *}" ;;
      *) WHY="cannot copy ${1##*/}" ;;
    esac
    rm -f "$3"; return 2
  fi
  if [ "$APP_FILE_REQUIRE_VERIFY" = 1 ]; then
    WHY="no glassworks_verify in the boot image"; return 2
  fi
  src_=$APP_DATA/files/$1
  [ -e "$src_" ] || [ -L "$src_" ] || return 1
  p_=$APP_DATA
  for seg_ in files $(printf '%s' "$1" | tr '/' ' '); do
    p_=$p_/$seg_
    [ ! -L "$p_" ] || { WHY="${1##*/} refused: symlink"; return 2; }
    [ "$(stat -c %u "$p_" 2>/dev/null)" = "$APP_UID" ] || { WHY="${1##*/} refused: wrong owner"; return 2; }
  done
  [ -f "$src_" ] || { WHY="${1##*/} refused: not a regular file"; return 2; }
  [ "$(stat -c %h "$src_" 2>/dev/null)" = 1 ] || { WHY="${1##*/} refused: extra hard links"; return 2; }
  sz_=$(stat -c %s "$src_" 2>/dev/null)
  case "$2" in
    max:*) max_=${2#max:}; [ -n "$sz_" ] && [ "$sz_" -le "$max_" ] || { WHY="${1##*/} refused: too large"; return 2; } ;;
    *) [ "$sz_" = "$2" ] || { WHY="${1##*/} refused: wrong size"; return 2; } ;;
  esac
  TAKE_MTIME=$(stat -c %Y "$src_" 2>/dev/null || echo 0)
  ( umask 077; cp "$src_" "$3" ) || { rm -f "$3"; WHY="cannot copy ${1##*/}"; return 2; }
  [ "$4" = move ] && rm -f "$src_"
  return 0
}

# Manage's one fixed command. Even on frames where the app can't set ctl.start, the agent can.
# Properties are hints only. The updater checks the ticket against this boot, PackageManager and the clock.
optimize_request() {
  [ "$GW_OPTIMIZE" = 1 ] || return 0
  # Some installers send ctl.start only once. Keep the three recovery starts with the
  # outstanding APK so restarting the agent doesn't reset the limit.
  apk_=$APP_DATA/files/update/pending.apk
  attempts_=$DIR/apk-starts
  if [ -f "$apk_" ] && [ "$(getprop sys.glassworks.update.status)" = requested ]; then
    case "$(getprop init.svc.glassworks_update)" in ""|stopped) ;; *) return 0 ;; esac
    id_=$(stat -c %Y:%s:%i "$apk_" 2>/dev/null) || return 0
    last_=$(cat "$attempts_" 2>/dev/null)
    [ "$(getprop sys.glassworks.update.status)" = requested ] || return 0
    case "$last_" in
      "$id_ 1") next_=2 ;;
      "$id_ 2") next_=3 ;;
      "$id_ 3") setp sys.glassworks.update.status "error: updater did not start after three attempts"; return 0 ;;
      *) next_=1 ;;
    esac
    echo "$id_ $next_" > "$attempts_" || { setp sys.glassworks.update.status "error: cannot record updater attempt"; return 0; }
    setprop ctl.start glassworks_update
    return 0
  fi
  [ ! -f "$attempts_" ] || rm -f "$attempts_"
  [ -f "$APP_DATA/files/optimize" ] && [ -x "$VERIFY" ] || return 0
  take_app_file optimize 8 "$DIR/optimize" move || return 0
  cmd_=$(cat "$DIR/optimize"); rm -f "$DIR/optimize"
  [ "$cmd_" = optimize ] || return 0
  now_=$(date +%s)
  case "$now_" in ''|*[!0-9]*) return 0 ;; esac
  case "$TAKE_MTIME" in ''|*[!0-9]*) return 0 ;; esac
  age_=$((now_ - TAKE_MTIME))
  [ "$age_" -ge 0 ] && [ "$age_" -le 120 ] || return 0
  [ "$(getprop init.svc.glassworks_bundle)" = running ] && return 0
  # A disabled oneshot may have no init.svc value before its first start.
  case "$(getprop init.svc.glassworks_update)" in ""|stopped) ;; *) return 0 ;; esac
  stage_=${GWU_STAGE:-/data/glassworks/update}
  mkdir -p "$stage_" && chown root:root "${stage_%/*}" "$stage_" && chmod 700 "${stage_%/*}" "$stage_" || return 1
  boot_=$(adb_boot_id)
  [ "$boot_" != unknown ] || return 0
  echo "$APP_UID $TAKE_MTIME $boot_" > "$stage_/optimize.tmp" && mv "$stage_/optimize.tmp" "$stage_/optimize" || return 1
  setprop ctl.start glassworks_update
}

# --- time zone (time-zone) -----------------------------------------------------------------------
# Keeps the owner's zone: persist.glassworks.timezone (the installer or the app sets it) is applied with
# `service call alarm 3 s16 <id>` (AlarmManager.setTimeZone) whenever persist.sys.timezone differs, every 5 s
# for the first 10 minutes, then every 15 s. A zone Android refuses is reported once and not tried again until
# the wanted zone changes.
TZ_PROP=persist.glassworks.timezone
TZ_STATUS=sys.glassworks.timezone.status
TZ_ADOPT=${TZ_ADOPT:-0}
TZ_ADOPT_SKIP=${TZ_ADOPT_SKIP:-}
TZ_OFF_AS_NONE=${TZ_OFF_AS_NONE:-1}
TZ_NONE_MSG=${TZ_NONE_MSG:-"none: no time zone chosen"}
TZ_PID=""; TZ_BAD=""; TZ_SHOWN=""

tz_valid() { # an Olson id: letters/digits/_+- in up to 3 /-separated parts, or UTC/GMT forms
  case "$1" in ""|/*|*/|*//*|*[!A-Za-z0-9_+/-]*) return 1 ;; esac
  [ ${#1} -le 64 ] && [ "$(echo "$1" | tr -cd / | wc -c)" -le 2 ]
}
tz_say() { [ "$1" = "$TZ_SHOWN" ] && return 0; TZ_SHOWN=$1; setp $TZ_STATUS "$1"; say "time zone: $1"; }
tz_check() {
  want_=$(getprop $TZ_PROP); have_=$(getprop persist.sys.timezone)
  if [ -z "$want_" ]; then
    if [ "$TZ_ADOPT" = 1 ] && tz_valid "$have_" && [ "$have_" != "$TZ_ADOPT_SKIP" ] && [ "$have_" != GMT ] && [ "$have_" != UTC ]; then
      setprop $TZ_PROP "$have_"; say "time zone: adopted $have_ as the zone to keep"; want_=$have_
    else
      tz_say "$TZ_NONE_MSG"; return 0
    fi
  elif [ "$want_" = "(off)" ] && [ "$TZ_OFF_AS_NONE" = 1 ]; then
    tz_say "none: off"; return 0
  fi
  if ! tz_valid "$want_"; then tz_say "error: '$(printf '%.24s' "$want_")' is not a time zone id"; return 0; fi
  if [ "$want_" = "$have_" ]; then TZ_BAD=""; tz_say "ok $want_"; return 0; fi
  [ "$want_" = "$TZ_BAD" ] && return 0     # Android refused it before: don't loop on it
  [ "$(settings get global auto_time_zone 2>/dev/null)" = 0 ] || settings put global auto_time_zone 0 2>/dev/null
  service call alarm 3 s16 "$want_" >/dev/null 2>&1
  i_=0; while [ "$(getprop persist.sys.timezone)" != "$want_" ] && [ $i_ -lt 20 ]; do sleep 0.1; i_=$((i_ + 1)); done
  now_=$(getprop persist.sys.timezone)
  if [ "$now_" = "$want_" ]; then
    say "time zone: ${have_:-unset} -> $want_ (re-applied)"; tz_say "ok $want_"
  else
    TZ_BAD=$want_; tz_say "error $want_: Android did not accept it (now ${now_:-unset})"
  fi
}
tz_start() { # one check now, then the loop, which ends with the agent
  tz_check
  parent_=$$
  ( t0_=$(date +%s)
    while :; do
      if [ $(( $(date +%s) - t0_ )) -lt 600 ]; then sleep ${GWA_TZ_SLEEP:-5}; else sleep 15; fi
      kill -0 "$parent_" 2>/dev/null || exit 0
      tz_check
    done ) &
  TZ_PID=$!
}
tz_stop() { alive "$TZ_PID" && kill "$TZ_PID"; TZ_PID=""; }

# --- addresses as /proc/net prints them & the setup hotspot's captive portal (hotspot-portal) ----
# While the kiosk's setup hotspot is up it runs a DNS responder on udp:$PORTAL_DNS and an HTTP redirect
# to its setup page on tcp:$PORTAL_HTTP, bound to the AP's own addresses only. This loop sends the
# hotspot's udp:53 and tcp:80 to them (nat PREROUTING, chain $PORTAL_CHAIN). Rules exist only while
# hostapd runs, the kiosk's uid owns both sockets bound to one IPv4 address, and that address is on a
# Wi-Fi interface. IPv6 nat is used automatically when the kernel supports ip6tables -t nat
# (CONFIG_IP6_NF_NAT, checked via $PROC_NET/ip6_tables_names).
PROC_NET=${GWA_PROC_NET:-/proc/net}
PORTAL_DNS=8053
PORTAL_HTTP=8098
PORTAL_CHAIN=GWPORTAL
PORTAL_PROP=sys.glassworks.portal.status
PORTAL_EVERY=${GWA_PORTAL_SLEEP:-2}
PORTAL_STATE=""; PORTAL_SHOWN=""; PORTAL_PID=""

hex_ip4() { # 8 hex digits as /proc/net/tcp prints them (little-endian) -> dotted
  h4_=$((0x$1)); echo "$((h4_ & 255)).$(((h4_ >> 8) & 255)).$(((h4_ >> 16) & 255)).$(((h4_ >> 24) & 255))"
}
hex_ip6() { # 32 hex digits, four little-endian words -> 8 groups without leading zeros; IPv4-mapped -> dotted
  case "$1" in 0000000000000000[Ff][Ff][Ff][Ff]0000*) hex_ip4 "${1#????????????????????????}"; return ;; esac
  o6_=""; r6_=$1
  while [ -n "$r6_" ]; do
    w6_=${r6_%"${r6_#????????}"}; r6_=${r6_#????????}; w6_=$((0x$w6_))
    o6_="$o6_:$(printf '%x:%x' $(( ((w6_ & 255) << 8) | ((w6_ >> 8) & 255) )) $(( (((w6_ >> 16) & 255) << 8) | ((w6_ >> 24) & 255) )))"
  done
  echo "${o6_#:}"
}
ip6_canon() { # an IPv6 address, short (2001:db8::1) or full -> 8 groups, lower case, no leading zeros (as hex_ip6)
  c_=$(printf '%s' "${1%%/*}" | tr 'A-F' 'a-f')
  case "$c_" in *::*) l6_=${c_%%::*}; r6_=${c_#*::} ;; *) l6_=$c_; r6_=- ;; esac
  o6_=""; n6_=0; ro6_=""
  for g_ in $(printf '%s' "$l6_" | tr ':' ' '); do o6_="$o6_:$(printf '%x' $((0x$g_)))"; n6_=$((n6_ + 1)); done
  if [ "$r6_" != - ]; then
    for g_ in $(printf '%s' "$r6_" | tr ':' ' '); do ro6_="$ro6_:$(printf '%x' $((0x$g_)))"; n6_=$((n6_ + 1)); done
    while [ "$n6_" -lt 8 ]; do o6_="$o6_:0"; n6_=$((n6_ + 1)); done
  fi
  echo "${o6_#:}$ro6_"
}
ip4_net() { # a.b.c.d prefix -> the network address (192.168.43.1 24 -> 192.168.43.0), as iptables-save prints -s
  in_=$2; ir_=""
  for io_ in $(printf '%s' "$1" | tr '.' ' '); do
    if [ "$in_" -ge 8 ]; then im_=255; in_=$((in_ - 8)); elif [ "$in_" -gt 0 ]; then im_=$(( (255 << (8 - in_)) & 255 )); in_=0; else im_=0; fi
    ir_="$ir_.$((io_ & im_))"
  done
  echo "${ir_#.}"
}

# The kiosk's sockets on one address: family proto port [state] -> each address (4: dotted, 6: hex).
# Android's Java sockets are dual-stack, so a bind to an IPv4 address shows in udp6/tcp6 as IPv4-mapped.
portal_addrs() {
  pp_=$(printf '%04X' "$3")
  for f_ in "$PROC_NET/$2" "$PROC_NET/${2}6"; do
    [ -r "$f_" ] || continue
    while read -r sl_ loc_ rem_ st_ q_ t_ r_ uid_ rest_; do
      [ "$uid_" = "$APP_UID" ] && [ "${loc_##*:}" = "$pp_" ] || continue
      [ -z "$4" ] || [ "$st_" = "$4" ] || continue
      a_=${loc_%:*}
      # 4: a wildcard bind comes out as 0.0.0.0, which no interface has, so portal_wanted drops it
      case "$1:${#a_}:$a_" in
        4:8:*) hex_ip4 "$a_" ;;
        4:32:0000000000000000[Ff][Ff][Ff][Ff]0000*) hex_ip4 "${a_#????????????????????????}" ;;
        6:32:0000000000000000[Ff][Ff][Ff][Ff]0000*|6:32:[Ff][Ee]80*) ;;
        6:32:*[!0]*) echo "$a_" ;;
      esac
    done < "$f_"
  done
}

# What the rules should be now: "<iface> <v4 address> <v4 prefix> [<v6 address>]", or nothing.
portal_wanted() {
  [ -n "$(pidof hostapd 2>/dev/null)" ] || return 0
  [ -n "$APP_UID" ] || APP_UID=$(stat -c %u "$APP_DATA" 2>/dev/null)
  case "$APP_UID" in ''|*[!0-9]*) return 0 ;; esac
  [ "$APP_UID" -ge 10000 ] || return 0
  set -- $(portal_addrs 4 udp $PORTAL_DNS); [ $# = 1 ] || return 0; a4_=$1
  set -- $(portal_addrs 4 tcp $PORTAL_HTTP 0A); [ "$*" = "$a4_" ] || return 0
  # "23: wlan0    inet 192.168.43.1/24 brd ... scope global wlan0"
  set -- $(ip -4 -o addr show 2>/dev/null | while read -r n_ i_ f_ c_ rest_; do
    [ "$f_" = inet ] && [ "${c_%/*}" = "$a4_" ] && echo "$i_ ${c_#*/}"
  done)
  case "$1" in wlan[0-9]*|ap[0-9]*|swlan[0-9]*|softap[0-9]*) ;; *) return 0 ;; esac   # also: no interface has it
  case "$2" in ''|*[!0-9]*) return 0 ;; esac
  [ "$2" -ge 16 ] && [ "$2" -le 30 ] || return 0
  w_="$1 $a4_ $2"
  set -- $(portal_addrs 6 udp $PORTAL_DNS)
  [ $# = 1 ] && w_="$w_ $(hex_ip6 "$1")"
  echo "$w_"
}

portal_rules() { # family iface v4 prefix [v6]
  if [ "$1" = 4 ]; then
    echo "-A $PORTAL_CHAIN -s $3/$4 -d $3/32 -i $2 -p udp -m udp --dport 53 -j DNAT --to-destination $3:$PORTAL_DNS"
    echo "-A $PORTAL_CHAIN -s $3/$4 -d $3/32 -i $2 -p tcp -m tcp --dport 80 -j DNAT --to-destination $3:$PORTAL_HTTP"
  elif [ -n "$5" ]; then
    echo "-A $PORTAL_CHAIN -d $5/128 -i $2 -p udp -m udp --dport 53 -j DNAT --to-destination [$5]:$PORTAL_DNS"
  fi
}
portal_save() { if [ "$1" = 6 ]; then ip6tables-save -t nat; else iptables-save -t nat; fi; }
# Kernels without CONFIG_IP6_NF_NAT (e.g. RK3566 on Shelly XL) have no ip6tables nat table.
# Skip family 6 when $PROC_NET/ip6_tables_names is readable and omits "nat" (or GWA_IP6_NAT=0 in tests).
portal_has_nat6() {
  [ "${GWA_IP6_NAT:-}" = 0 ] && return 1
  [ "${GWA_IP6_NAT:-}" = 1 ] && return 0
  [ ! -r "$PROC_NET/ip6_tables_names" ] || grep -qx nat "$PROC_NET/ip6_tables_names" 2>/dev/null
}
portal_families() { if portal_has_nat6; then echo "4 6"; else echo "4"; fi; }

portal_ok() { # family "<iface> <v4> <prefix> [<v6>]"
  s_=$(portal_save $1) || return 1
  set -- $1 $2
  n_=$(portal_rules "$@" | grep -c .)
  [ "$(printf '%s\n' "$s_" | grep -c "^-A $PORTAL_CHAIN ")" = "$n_" ] || return 1
  if [ "$1" = 4 ]; then
    net_=$(ip4_net "$3" "$4")
    for p_ in $PORTAL_DNS $PORTAL_HTTP; do
      printf '%s\n' "$s_" | grep -qE "^-A $PORTAL_CHAIN -s ($3|$net_)/$4 -d $3/32 -i $2 .*--to-destination $3:$p_\$" || return 1
    done
  elif [ -n "$5" ]; then
    l_=$(printf '%s\n' "$s_" | grep "^-A $PORTAL_CHAIN .*-i $2 .*--to-destination \[[0-9a-fA-F:]*\]:$PORTAL_DNS\$") || return 1
    d_=$(printf '%s\n' "$l_" | sed -n 's/.* -d \([0-9a-fA-F:]*\)\/128 .*/\1/p')
    t_=$(printf '%s\n' "$l_" | sed -n 's/.*--to-destination \[\([0-9a-fA-F:]*\)\]:.*/\1/p')
    w6_=$(ip6_canon "$5")
    [ -n "$d_" ] && [ "$(ip6_canon "$d_")" = "$w6_" ] && [ "$(ip6_canon "$t_")" = "$w6_" ] || return 1
  fi
  [ "$(printf '%s\n' "$s_" | grep -c "^-A PREROUTING .*-j $PORTAL_CHAIN\$")" = 1 ]
}

portal_clear() { # removes everything of ours, every supported family. 1 when a table couldn't be read or stays
  r_=0
  for f_ in $(portal_families); do
    s_=$(portal_save $f_ 2>/dev/null) || { r_=1; continue; }
    case "$s_" in *"$PORTAL_CHAIN"*) ;; *) continue ;; esac
    printf '%s\n' "$s_" | grep "^-A PREROUTING .*-j $PORTAL_CHAIN\$" | while read -r l_; do
      # shellcheck disable=SC2086
      ipt $f_ -t nat -D ${l_#-A } 2>/dev/null
    done
    ipt $f_ -t nat -F $PORTAL_CHAIN 2>/dev/null; ipt $f_ -t nat -X $PORTAL_CHAIN 2>/dev/null
    s_=$(portal_save $f_ 2>/dev/null) || { r_=1; continue; }
    case "$s_" in *"$PORTAL_CHAIN"*) r_=1 ;; esac
  done
  return $r_
}

portal_set() { # family "<iface> <v4> <prefix> [<v6>]": the chain's contents (atomic), then one jump
  f_=$1; set -- $1 $2
  {
    echo "*nat"
    echo ":$PORTAL_CHAIN - [0:0]"
    portal_rules "$@"
    echo "COMMIT"
  } | if [ "$f_" = 6 ]; then ip6tables-restore -w 5 --noflush; else iptables-restore -w 5 --noflush; fi || return 1
  [ "$(portal_save $f_ | grep -c "^-A PREROUTING .*-j $PORTAL_CHAIN\$")" = 1 ] && return 0
  portal_save $f_ | grep "^-A PREROUTING .*-j $PORTAL_CHAIN\$" | while read -r l_; do
    # shellcheck disable=SC2086
    ipt $f_ -t nat -D ${l_#-A }
  done
  ipt $f_ -t nat -I PREROUTING 1 -j $PORTAL_CHAIN
}

portal_say() { [ "$1" = "$PORTAL_SHOWN" ] && return 0; PORTAL_SHOWN=$1; setp $PORTAL_PROP "$1"; say "setup hotspot portal: $1"; }
portal_check() {
  w_=$(portal_wanted)
  if [ -z "$w_" ]; then
    [ "$PORTAL_STATE" = off ] && return 0
    if portal_clear; then PORTAL_STATE=off; portal_say off; else portal_say "error: the rules could not be removed yet"; fi
    return 0
  fi
  ok6_=1; portal_has_nat6 && ok6_=0
  if portal_ok 4 "$w_" && { [ $ok6_ = 1 ] || portal_ok 6 "$w_"; }; then
    PORTAL_STATE=$w_; portal_say "on ${w_%% *}"
  else
    portal_clear
    if portal_set 4 "$w_" && { [ $ok6_ = 1 ] || portal_set 6 "$w_"; } && portal_ok 4 "$w_" && { [ $ok6_ = 1 ] || portal_ok 6 "$w_"; }; then
      PORTAL_STATE=$w_; portal_say "on ${w_%% *}"
    else
      if portal_clear; then PORTAL_STATE=off; else PORTAL_STATE=""; fi
      portal_say "error: iptables refused the rules"
    fi
  fi
}
portal_start() { # one check now (also removes an earlier run's rules), then the loop
  portal_check
  parent_=$$
  ( while :; do
      sleep "$PORTAL_EVERY"
      if ! kill -0 "$parent_" 2>/dev/null; then
        i_=0; until portal_clear || [ $i_ -ge 30 ]; do sleep "$PORTAL_EVERY"; i_=$((i_ + 1)); done
        exit 0
      fi
      portal_check
    done ) &
  PORTAL_PID=$!
}
portal_stop() { alive "$PORTAL_PID" && kill "$PORTAL_PID"; PORTAL_PID=""; }

# --- runtime resource overlays via Magisk module (hotspot-name + optional frame overlays) --------
# Manages one Magisk module ($OV_MODS/$OV_MOD_ID) mounting preinstalled RRO APKs under $OV_PART_DIR
# (default system/product/overlay). Each entry in $OV_ENTRIES is "<apk-file>:<OverlayName>":
#   - hotspot-name.apk is wanted unless persist.glassworks.hotspot_name=android (the undo)
#   - any other entry (e.g. boot-strings.apk) is wanted whenever its APK is available
# Staged under $DIR (never in $OV_MODS, where Magisk loads every directory). When the existing module
# already holds the same set of overlay directories, changed APKs are swapped in place by rename so the
# module directory and its operator disable switch never move.
OV_MODS=${GWA_MODULES:-/data/adb/modules}
OV_MOD_ID=${OV_MOD_ID:-glassworks_overlays}
OV_MOD_NAME=${OV_MOD_NAME:-"Glassworks overlays"}
OV_MOD_DESC=${OV_MOD_DESC:-"Glassworks resource overlays (installed by the frame agent)"}
OV_PART_DIR=${OV_PART_DIR:-system/product/overlay}
OV_ENTRIES=${OV_ENTRIES:-"hotspot-name.apk:GlassworksHotspotName"}
OV_ALLOW_BOOT=${OV_ALLOW_BOOT:-1}
OV_MAGISK_BB=${GWA_MAGISK_BB:-/data/adb/magisk/busybox}
HN_PROP=persist.glassworks.hotspot_name
HN_STATUS=sys.glassworks.hotspot_name.status
HN_PKG=${HN_PKG:-}
HN_OVERLAY_NAME=${HN_OVERLAY_NAME:-GlassworksHotspotName}

hn_say() { setp $HN_STATUS "$1"; say "hotspot name: $1"; }
ov_src() { # overlay file name -> source path, or nothing
  if [ -n "$DEV" ] && [ -f "$DIR/$1" ] && [ ! -L "$DIR/$1" ]; then echo "$DIR/$1"
  elif [ -n "$RBUNDLE" ] && [ -f "$RBUNDLE/$1" ] && [ ! -L "$RBUNDLE/$1" ]; then echo "$RBUNDLE/$1"
  elif [ "$OV_ALLOW_BOOT" = 1 ] && [ -n "$BOOT" ] && [ -f "$BOOT/$1" ] && [ ! -L "$BOOT/$1" ]; then echo "$BOOT/$1"; fi
}
ov_rel() { # OverlayName -> its APK's path inside the module
  if [ "${OV_FLAT:-}" = 1 ]; then echo "$OV_PART_DIR/$1.apk"; else echo "$OV_PART_DIR/$1/$1.apk"; fi
}
ov_same_set() { # mod-dir wanted-names -> 0 when mod-dir holds exactly those overlays (directories, or APKs if flat)
  [ -f "$1/module.prop" ] && [ -d "$1/$OV_PART_DIR" ] || return 1
  oh_=$(ls -A "$1/$OV_PART_DIR" 2>/dev/null | sort | tr '\n' ' ')
  if [ "${OV_FLAT:-}" = 1 ]; then
    ow_=$(for on_ in $2; do echo "$on_.apk"; done | sort | tr '\n' ' ')
    [ "$oh_" = "$ow_" ] || return 1
    for on_ in $2; do [ -f "$1/$(ov_rel "$on_")" ] && [ ! -L "$1/$(ov_rel "$on_")" ] || return 1; done
    return 0
  fi
  ow_=$(printf '%s\n' $2 | sort | tr '\n' ' ')
  [ "$oh_" = "$ow_" ] || return 1
  for on_ in $2; do [ -d "$1/$OV_PART_DIR/$on_" ] || return 1; done
  return 0
}
ov_apply() {
  mod_=${OV_MOD:-$OV_MODS/$OV_MOD_ID}
  stage_=${OV_STAGE:-$DIR/overlays-module.new}
  newapk_=${OV_NEWAPK:-$DIR/overlay.apk.new}
  live_dir_=${GWA_OV_LIVE:-/${OV_PART_DIR#system/}}
  live_rel_=$(ov_rel "$HN_OVERLAY_NAME"); live_apk_=${GWA_HN_LIVE:-$live_dir_/${live_rel_#"$OV_PART_DIR"/}}
  rm -rf "$stage_" "$newapk_"
  if [ -e "$stage_" ] || [ -e "$newapk_" ]; then hn_say "error: could not clear an earlier run's stage"; return 0; fi

  hn_want=android
  want_pairs=""
  want_names=""
  hn_prop_val=$(getprop $HN_PROP)
  for e_ in $OV_ENTRIES; do
    ef_=${e_%:*}; en_=${e_#*:}
    es_=$(ov_src "$ef_")
    if [ "$ef_" = hotspot-name.apk ]; then
      if [ "$hn_prop_val" != android ] && [ -n "$es_" ]; then
        hn_want=glassworks
      else
        es_=""
      fi
    fi
    if [ -n "$es_" ]; then
      want_pairs="$want_pairs $es_:$en_"
      want_names="$want_names $en_"
    fi
  done
  want_pairs=${want_pairs# }; want_names=${want_names# }

  if [ -z "$want_pairs" ]; then
    if [ -e "$mod_" ]; then
      if ! rm -rf "$mod_" || [ -e "$mod_" ]; then hn_say "error: could not remove the module"; return 0; fi
      say "overlays: module removed (Android's own names from the next restart)"
    fi
  elif ov_same_set "$mod_" "$want_names"; then
    for pair_ in $want_pairs; do
      es_=${pair_%:*}; en_=${pair_#*:}
      dst_=$mod_/$(ov_rel "$en_")
      if ! cmp -s "$es_" "$dst_"; then
        if ! { cp "$es_" "$newapk_" && chown root:root "$newapk_" && chmod 644 "$newapk_"; }; then
          rm -f "$newapk_"; hn_say "error: could not write the module"; return 0
        fi
        chcon u:object_r:system_file:s0 "$newapk_" 2>/dev/null
        if ! mv "$newapk_" "$dst_"; then rm -f "$newapk_"; hn_say "error: could not put the module in place"; return 0; fi
        say "overlays: updated $en_ in the module (from the next restart)"
      fi
    done
  else
    [ -d "$OV_MODS" ] || { hn_say "error: no Magisk modules dir"; return 0; }
    t_=$stage_
    if ! { mkdir -p "$t_" &&
        printf '%s\n' "id=$OV_MOD_ID" "name=$OV_MOD_NAME" "version=1" "versionCode=1" "author=Glassworks" \
          "description=$OV_MOD_DESC" > "$t_/module.prop"; }; then
      rm -rf "$t_"; hn_say "error: could not write the module"; return 0
    fi
    for pair_ in $want_pairs; do
      es_=${pair_%:*}; en_=${pair_#*:}; p_=$t_/$(ov_rel "$en_")
      if ! { mkdir -p "${p_%/*}" && cp "$es_" "$p_"; }; then
        rm -rf "$t_"; hn_say "error: could not write the module"; return 0
      fi
    done
    if ! { { [ ! -e "$mod_/disable" ] || : > "$t_/disable"; } &&
        chown -R root:root "$t_" && find "$t_" -type d -exec chmod 755 {} + && find "$t_" -type f -exec chmod 644 {} +; }; then
      rm -rf "$t_"; hn_say "error: could not write the module"; return 0
    fi
    chcon -R u:object_r:system_file:s0 "$t_" 2>/dev/null
    if { [ -e "$mod_" ] && ! rm -rf "$mod_"; } || [ -e "$mod_" ] || ! mv "$t_" "$mod_"; then
      rm -rf "$t_"; hn_say "error: could not put the module in place"; return 0
    fi
    say "overlays: module in place (from the next restart)"
  fi

  [ -n "$HN_PKG" ] || return 0
  off_=""; if [ "$hn_want" = glassworks ] && [ -e "$mod_/disable" ]; then hn_want=android; off_=1; fi
  noenv_=""; if [ "$hn_want" = glassworks ] && [ ! -f "$OV_MAGISK_BB" ]; then hn_want=android; noenv_=1; fi
  if [ -n "${HN_LIVE_LIST:-}" ]; then
    # Android 8.x: the overlays zygote applied to framework-res this boot, one "<apk> <idmap>" per line
    live_=android
    [ -f "$live_apk_" ] && grep -qF "$live_apk_ " "$HN_LIVE_LIST" 2>/dev/null && live_=glassworks
  else
    if ! o_=$(timeout ${GWA_HN_TIMEOUT:-${GWA_OV_TIMEOUT:-20}} cmd overlay list "$HN_PKG" 2>/dev/null); then
      hn_say "error: Android didn't say whether the overlay is on"; return 0
    fi
    case "$o_" in *"[x] $HN_PKG"*) if [ -f "$live_apk_" ]; then live_=glassworks; else live_=android; fi ;; *) live_=android ;; esac
  fi
  if [ "$hn_want" != "$live_" ]; then hn_say "$hn_want after a restart"
  elif [ -n "$off_" ]; then hn_say "android: the module is disabled in Magisk"
  elif [ -n "$noenv_" ]; then hn_say "android: Magisk loads no modules here (no $OV_MAGISK_BB)"
  else hn_say "$hn_want"; fi
}

# --- Bluetooth adapter address (bluetooth-address) -----------------------------------------------
# Android 10+ hides the adapter's MAC from apps; the Bluetooth proxy sends it to Home Assistant. Once
# Android knows a real one, it goes to $PUB_DIR/bluetooth-address (root 0644). Tried at most once a
# minute until then. Never logged.
BT_DONE=""; BT_NEXT=0
bt_valid() { # AA:BB:CC:DD:EE:FF, and not a placeholder Android hands out
  h_='[0-9A-Fa-f][0-9A-Fa-f]'
  case "$1" in $h_:$h_:$h_:$h_:$h_:$h_) ;; *) return 1 ;; esac
  case "$(echo "$1" | tr a-f A-F)" in 00:00:00:00:00:00|02:00:00:00:00:00|FF:FF:FF:FF:FF:FF) return 1 ;; esac
  return 0
}
bt_publish() {
  [ -n "$BT_DONE" ] && return 0
  now_=$(date +%s); [ "$now_" -lt "$BT_NEXT" ] && return 0
  BT_NEXT=$((now_ + ${GWA_BT_EVERY:-60}))
  a_=$(timeout ${GWA_BT_TIMEOUT:-10} settings get secure bluetooth_address 2>/dev/null) || a_=""
  a_=$(printf '%s' "$a_" | tr -d '\r')
  bt_valid "$a_" || return 0
  a_=$(echo "$a_" | tr a-f A-F)
  if [ -L "$PUB_DIR" ] || { [ -e "$PUB_DIR" ] && [ ! -d "$PUB_DIR" ]; }; then rm -rf "$PUB_DIR"; fi
  mkdir -p "$PUB_DIR" && chown root:root "$PUB_DIR" && chmod 755 "$PUB_DIR" || return 0
  gw_pub_label "$PUB_DIR"
  if [ -L "$PUB_DIR/bluetooth-address" ] || [ "$(cat "$PUB_DIR/bluetooth-address" 2>/dev/null)" != "$a_" ]; then
    rm -f "$PUB_DIR/.bluetooth-address.tmp" "$PUB_DIR/bluetooth-address"
    { echo "$a_" > "$PUB_DIR/.bluetooth-address.tmp" && chmod 644 "$PUB_DIR/.bluetooth-address.tmp" &&
      gw_pub_label "$PUB_DIR/.bluetooth-address.tmp" &&
      mv -f "$PUB_DIR/.bluetooth-address.tmp" "$PUB_DIR/bluetooth-address"; } || return 0
  fi
  BT_DONE=1; say "bluetooth address published for the app"
}

# --- computers allowed over ADB (Manage's Security page) & ADB hardening / Network ADB -----------
# Manages /data/misc/adb/adb_keys for Manage's Security page: watches AdbDebuggingManager (Android 10+)
# or UsbDebuggingManager (Android 8.1) logcat lines from system_server, publishes $PUB_DIR/adb-asking,
# $PUB_DIR/adb-keys, and $PUB_DIR/adb-net, handles app allow/once/remove/net-on/net-off requests via
# files/adb/request, turns off Android's 7-day adb key timeout (Android 10+), and restores boot-image
# installer keys unless explicitly revoked. Frames with stock ro.adb.secure=0 or TCP ADB can also call
# adb_harden to enforce ro.adb.secure=1 via resetprop and enforce Network ADB leases (port 5556; port
# 5555 is always kept closed).
ADB_KEYS=${GWA_ADB_KEYS:-/data/misc/adb/adb_keys}
ADB_STATUS=sys.glassworks.adb.status
ADB_AUTH=sys.glassworks.adb.auth
ADB_AUTH_PROP=persist.glassworks.adb_auth
ADB_NET_STATUS=sys.glassworks.adb.network
ADB_NET_PORT=${GWA_ADB_NET_PORT:-5556}
ADB_LOG_TAG=${ADB_LOG_TAG:-AdbDebuggingManager}
ADB_SVC=${ADB_SVC:-adb}
ADB_ALLOW_TX=${ADB_ALLOW_TX:-1}
ADB_HAS_TIMEOUT=${ADB_HAS_TIMEOUT:-1}
APP_ADB_REQ=adb/request
ADB_ASK=$DIR/adb-asking
ADB_REVOKED=$DIR/adb-revoked
ADB_ONCE=$DIR/adb-once
ADB_NET_STATE=$DIR/adb-net
ADB_DIALOG=com.android.systemui/com.android.systemui.usb.UsbDebuggingActivity
ADB_DLG=$DIR/adb-dialog
ADB_TAB=$(printf '\t')
ADB_TTL=${GWA_ADB_TTL:-600}
ADB_PROC_UPTIME=${GWA_PROC_UPTIME:-/proc/uptime}
ADB_BOOT_ID=${GWA_BOOT_ID:-/proc/sys/kernel/random/boot_id}
ADB_PID=""; ADB_BY=""; ADB_LISTED=""; ADB_WHY=""; ADB_AUTH_SHOWN=""; ADB_NET_PUB_SHOWN=""; ADB_NET_WHY=""

adb_say() { [ "$1" = "$(getprop $ADB_STATUS)" ] && return 0; setp $ADB_STATUS "$1"; say "adb: $1"; }
adb_auth_say() { [ "$1" = "$ADB_AUTH_SHOWN" ] && return 0; ADB_AUTH_SHOWN=$1; setp $ADB_AUTH "$1"; say "adb auth: $1"; }
adb_resetprop() {
  if [ -n "$GWA_RESETPROP" ]; then "$GWA_RESETPROP" "$@"
  elif [ -x "$BOOT/resetprop" ]; then "$BOOT/resetprop" "$@"
  elif [ -x "$BOOT/magisk" ]; then "$BOOT/magisk" resetprop "$@"
  elif command -v resetprop >/dev/null 2>&1; then resetprop "$@"
  else return 1; fi
}
adb_uptime() { # monotonic seconds since boot (CLOCK_BOOTTIME, matching Android SystemClock.elapsedRealtime)
  if [ -n "${GWA_UPTIME:-}" ]; then echo "$GWA_UPTIME"; return 0; fi
  if [ -r "$ADB_PROC_UPTIME" ]; then
    read -r up_ _ < "$ADB_PROC_UPTIME" 2>/dev/null
    up_=${up_%%.*}
    case "$up_" in ''|*[!0-9]*) ;; *) echo "$up_"; return 0 ;; esac
  fi
  return 1
}
adb_boot_id() {
  if [ -n "${GWA_BOOT_ID_VAL:-}" ]; then echo "$GWA_BOOT_ID_VAL"; return 0; fi
  bid_=$(cat "$ADB_BOOT_ID" 2>/dev/null | tr -d ' \r\n')
  [ -n "$bid_" ] && echo "$bid_" || echo "unknown"
}
adb_net_now() { if [ -n "${GWA_NET_NOW:-}" ]; then echo "$GWA_NET_NOW"; else date +%s; fi; }
adb_net_secure() { # 0 only when adbd enforces RSA key authentication right now
  [ "$(getprop ro.adb.secure)" = 1 ] || { ADB_NET_WHY="ro.adb.secure is not 1"; return 1; }
  [ "$(getprop "$ADB_AUTH_PROP")" != off ] || { ADB_NET_WHY="adb key check is turned off"; return 1; }
  [ "$(getprop "$ADB_AUTH")" = on ] || { ADB_NET_WHY="adb key check is not active yet"; return 1; }
  ADB_NET_WHY=""
  return 0
}
adb_net_pub() { # file-line prop-status: publishes $PUB_DIR/adb-net and sys.glassworks.adb.network when changed
  if [ "$1" != "$ADB_NET_PUB_SHOWN" ] || [ ! -f "$PUB_DIR/adb-net" ]; then
    printf '%s\n' "$1" | adb_put adb-net && ADB_NET_PUB_SHOWN=$1
    setp "$ADB_NET_STATUS" "$2"
  fi
}
adb_net_apply() { # [force_restart]: enforces Network ADB lease & expiry, keeps port 5555 and unauthorized ports closed
  restart_=${1:-}
  want_net_=""
  net_mode_=""
  net_mono_dl_=0
  net_ep_dl_=0
  if [ -f "$ADB_NET_STATE" ] && [ ! -L "$ADB_NET_STATE" ]; then
    read -r sm_ sp_ sbid_ smono_ sen_ sep_ sdur_ _ < "$ADB_NET_STATE" 2>/dev/null || sm_=""
    if [ "$sm_" = forever ] && [ "$sp_" = "$ADB_NET_PORT" ]; then
      want_net_=1; net_mode_=forever
    elif [ "$sm_" = timed ] && [ "$sp_" = "$ADB_NET_PORT" ]; then
      case "$smono_$sen_$sep_$sdur_" in
        ''|*[!0-9]*) rm -f "$ADB_NET_STATE" ;;
        *)
          cur_bid_=$(adb_boot_id)
          cur_up_=$(adb_uptime 2>/dev/null) || cur_up_=""
          cur_ep_=$(adb_net_now)
          if [ -n "$cur_up_" ] && [ "$sbid_" = "$cur_bid_" ]; then
            if [ "$cur_up_" -ge "$smono_" ]; then
              rm -f "$ADB_NET_STATE"
              say "adb: network ADB lease expired"
            else
              want_net_=1; net_mode_=timed; net_mono_dl_=$smono_; net_ep_dl_=$sep_
            fi
          elif [ -n "$cur_up_" ] && [ "$cur_ep_" -ge "$sen_" ] && [ "$cur_ep_" -lt "$sep_" ]; then
            rem_=$((sep_ - cur_ep_))
            if [ "$rem_" -gt 0 ] && [ "$rem_" -le "$sdur_" ]; then
              new_mono_=$((cur_up_ + rem_))
              if ( umask 077; printf '%s\n' "timed $ADB_NET_PORT $cur_bid_ $new_mono_ $sen_ $sep_ $sdur_" > "$ADB_NET_STATE.tmp" ) &&
                 mv -f "$ADB_NET_STATE.tmp" "$ADB_NET_STATE"; then
                want_net_=1; net_mode_=timed; net_mono_dl_=$new_mono_; net_ep_dl_=$sep_
                say "adb: restored network ADB lease after reboot (${rem_}s remaining)"
              else
                rm -f "$ADB_NET_STATE.tmp" "$ADB_NET_STATE"
              fi
            else
              rm -f "$ADB_NET_STATE"
              say "adb: network ADB timed lease expired across reboot"
            fi
          else
            rm -f "$ADB_NET_STATE"
            say "adb: network ADB timed lease expired across reboot"
          fi ;;
      esac
    else
      rm -f "$ADB_NET_STATE"
    fi
  fi

  tp_=$(getprop service.adb.tcp.port)
  if ! adb_net_secure; then
    [ -e "$ADB_NET_STATE" ] && { rm -f "$ADB_NET_STATE" "$ADB_NET_STATE.tmp"; say "adb: cleared network ADB lease while auth is inactive"; }
    case "$tp_" in ''|-1|0) ;; *) setprop service.adb.tcp.port -1; restart_=1; say "adb: closed network port $tp_" ;; esac
    [ -n "$restart_" ] && setprop ctl.restart adbd
    adb_net_pub "blocked 0 none 0 0 $ADB_NET_WHY" "blocked: $ADB_NET_WHY"
    return 0
  fi

  if [ -n "$want_net_" ]; then
    if [ "$tp_" != "$ADB_NET_PORT" ]; then
      setprop service.adb.tcp.port "$ADB_NET_PORT"
      restart_=1
      say "adb: opened network port $ADB_NET_PORT ($net_mode_)"
    fi
    [ -n "$restart_" ] && setprop ctl.restart adbd
    if [ "$net_mode_" = forever ]; then
      adb_net_pub "on $ADB_NET_PORT forever 0 0" "on $ADB_NET_PORT forever"
    else
      adb_net_pub "on $ADB_NET_PORT timed $net_mono_dl_ $net_ep_dl_" "on $ADB_NET_PORT until $net_ep_dl_"
    fi
  else
    case "$tp_" in ''|-1|0) ;; *) setprop service.adb.tcp.port -1; restart_=1; say "adb: closed network port $tp_" ;; esac
    [ -n "$restart_" ] && setprop ctl.restart adbd
    adb_net_pub "off 0 none 0 0" "off"
  fi
}
adb_net_enable() { # id duration_s (0=forever | 1800 | 3600 | 28800 | 86400)
  case "$2" in
    0|1800|3600|28800|86400) ;;
    *) adb_answer "$1" error "invalid duration"; return 0 ;;
  esac
  if ! adb_net_secure; then
    adb_net_apply
    adb_answer "$1" error "insecure: $ADB_NET_WHY"
    return 0
  fi
  now_ep_=$(adb_net_now)
  if [ "$2" = 0 ]; then
    line_="forever $ADB_NET_PORT - 0 $now_ep_ 0 0"
  else
    now_up_=$(adb_uptime 2>/dev/null) || { adb_answer "$1" error "couldn't read uptime"; return 0; }
    bid_=$(adb_boot_id)
    mono_dl_=$((now_up_ + $2))
    ep_dl_=$((now_ep_ + $2))
    line_="timed $ADB_NET_PORT $bid_ $mono_dl_ $now_ep_ $ep_dl_ $2"
  fi
  if ! { ( umask 077; printf '%s\n' "$line_" > "$ADB_NET_STATE.tmp" ) && mv -f "$ADB_NET_STATE.tmp" "$ADB_NET_STATE"; }; then
    rm -f "$ADB_NET_STATE.tmp"
    adb_answer "$1" error "couldn't save network adb state"
    return 0
  fi
  if [ "$(timeout ${GWA_ADB_SETTINGS_TIMEOUT:-10} settings get global adb_enabled 2>/dev/null | tr -d '\r')" != 1 ]; then
    timeout ${GWA_ADB_SETTINGS_TIMEOUT:-10} settings put global adb_enabled 1 >/dev/null 2>&1 || true
  fi
  adb_net_apply
  if [ "$(getprop service.adb.tcp.port)" = "$ADB_NET_PORT" ]; then
    adb_answer "$1" ok "enabled $ADB_NET_PORT $2"
  else
    adb_answer "$1" error "couldn't open network adb port"
  fi
}
adb_net_disable() { # id
  rm -f "$ADB_NET_STATE" "$ADB_NET_STATE.tmp"
  adb_net_apply
  case "$(getprop service.adb.tcp.port)" in
    ''|-1|0) adb_answer "$1" ok "disabled" ;;
    *) adb_answer "$1" error "couldn't close network adb port" ;;
  esac
}
adb_harden() { # enforces ro.adb.secure=1 unless persist.glassworks.adb_auth=off, and enforces Network ADB / TCP port
  restart_=""
  want_=$(getprop $ADB_AUTH_PROP); [ "$want_" = off ] || want_=on
  live_=$(getprop ro.adb.secure)
  if [ "$want_" = on ] && [ "$live_" != 1 ]; then
    if adb_resetprop ro.adb.secure 1 2>/dev/null; then
      live_=$(getprop ro.adb.secure); restart_=1
    fi
  fi
  if [ "$want_" = off ]; then
    if [ "$live_" = 1 ]; then adb_auth_say "off after a restart"; else adb_auth_say off; fi
  else
    if [ "$live_" = 1 ]; then adb_auth_say on; else adb_auth_say "on after a restart"; fi
  fi
  adb_net_apply "$restart_"
}
adb_key() { # key line -> the key in it, as adbd reads the line: up to a space or tab, a carriage return in it ignored
  k_=${1%%[ $ADB_TAB]*}
  case "$k_" in *[!A-Za-z0-9+/=]*) k_=$(printf '%s' "$k_" | tr -d '\r\013\014') ;; esac
  printf '%s' "$k_"
}
adb_fp() { # key line -> its fingerprint (AA:BB:..., 16 pairs), or 1 when it isn't a key adb makes (524 bytes)
  b_=$(adb_key "$1")
  case "$b_" in ''|*[!A-Za-z0-9+/=]*) return 1 ;; esac
  [ ${#b_} = 700 ] || return 1
  [ $(( $(printf '%s' "$b_" | base64 -d 2>/dev/null | wc -c) + 0 )) -eq 524 ] || return 1
  h_=$(printf '%s' "$b_" | base64 -d 2>/dev/null | md5sum) || return 1
  h_=${h_%% *}; [ ${#h_} = 32 ] || return 1
  printf '%s\n' "$h_" | tr a-f A-F | sed 's/../&:/g; s/:$//'
}
# A key line -> the line we publish and hand to Android: the key, then its computer's name when that is printable ASCII
# of up to 64 bytes. With any other name (José@PC, a longer one, control characters) the key alone: it lets the computer
# in all the same, so it must be on the list. Bounded, so no name can grow the published files past what the app reads.
adb_line() {
  ln_=$(adb_key "$1"); nm_=${1#*[ $ADB_TAB]}
  if [ "$nm_" = "$1" ] || [ -z "$nm_" ] || [ ${#nm_} -gt 64 ]; then nm_=""; fi
  case "$nm_" in *[!\ -~]*) nm_="" ;; esac
  printf '%s\n' "$ln_${nm_:+ $nm_}"
}
adb_has() { # fingerprint -> 0 when a key with it is in $ADB_KEYS
  [ -n "$1" ] || return 1
  [ -f "$ADB_KEYS" ] || return 1
  while IFS= read -r hk_ || [ -n "$hk_" ]; do [ "$(adb_fp "$hk_")" = "$1" ] && return 0; done < "$ADB_KEYS"
  return 1
}
adb_put() { # name: stdin to $PUB_DIR/<name>, root 0644, atomically (a planted symlink is replaced, not followed)
  pt_=$PUB_DIR/.$1$ADB_BY.tmp   # the follower has its own: it and the main loop both publish adb-asking
  if [ -L "$PUB_DIR" ] || { [ -e "$PUB_DIR" ] && [ ! -d "$PUB_DIR" ]; }; then rm -rf "$PUB_DIR"; fi
  { mkdir -p "$PUB_DIR" && chown root:root "$PUB_DIR" && chmod 755 "$PUB_DIR"; } || { cat > /dev/null; return 1; }
  gw_pub_label "$PUB_DIR"
  rm -f "$pt_"
  cat > "$pt_" && chmod 644 "$pt_" && gw_pub_label "$pt_" && mv -f "$pt_" "$PUB_DIR/$1"
}
adb_installer() { # fingerprint -> 0 when it is the boot image's key
  [ -n "$1" ] || return 1
  [ -s "$BOOT/glassworks_adb_keys" ] || return 1
  while IFS= read -r ik_ || [ -n "$ik_" ]; do [ "$(adb_fp "$ik_")" = "$1" ] && return 0; done < "$BOOT/glassworks_adb_keys"
  return 1
}
# <fingerprint>: that computer isn't asking any more. The follower writes a new question at any moment, also while an
# Allow is being answered, so only a record that still holds this one goes: moved aside first, looked at, and put back
# when it is another computer's (unless a newer one took its place meanwhile).
adb_answered() {
  ao_=$ADB_ASK.old$ADB_BY
  mv -f "$ADB_ASK" "$ao_" 2>/dev/null || return 0
  read -r _ aw_ _ < "$ao_" 2>/dev/null
  if [ "$aw_" != "$1" ]; then ln "$ao_" "$ADB_ASK" 2>/dev/null; rm -f "$ao_"; return 0; fi
  rm -f "$ao_"; : | adb_put adb-asking
  # The follower writes its record first, then publishes it: one written since then could have been emptied here.
  if read -r at_n_ af_n_ ak_n_ < "$ADB_ASK" 2>/dev/null; then printf '%s %s %s\n' "${at_n_%.*}" "$af_n_" "$ak_n_" | adb_put adb-asking; fi
  return 0
}
adb_list() { # publishes $PUB_DIR/adb-keys when $ADB_KEYS changed (or [force])
  s_=$(stat -c %Y:%s:%i "$ADB_KEYS" 2>/dev/null)
  [ -z "$1" ] && [ "$s_" = "$ADB_LISTED" ] && [ -f "$PUB_DIR/adb-keys" ] && return 0
  { [ -f "$ADB_KEYS" ] && sn_=" " && while IFS= read -r lk_ || [ -n "$lk_" ]; do
      f_=$(adb_fp "$lk_") || continue
      case "$sn_" in *" $f_ "*) continue ;; esac; sn_="$sn_$f_ "; lk_=$(adb_line "$lk_")
      if adb_installer "$f_"; then echo "installer $f_ $lk_"; else echo "added $f_ $lk_"; fi
    done < "$ADB_KEYS"; } | adb_put adb-keys && ADB_LISTED=$s_
  [ -f "$ADB_ASK" ] && read -r _ af_ _ < "$ADB_ASK" 2>/dev/null && adb_has "$af_" && adb_answered "$af_"
  return 0
}
adb_write() { # file: replaces $ADB_KEYS with it, keeping owner, mode and label
  own_=$(stat -c %u:%g "$ADB_KEYS" 2>/dev/null); mode_=$(stat -c %a "$ADB_KEYS" 2>/dev/null)
  chown "${own_:-1000:2000}" "$1" && chmod "${mode_:-640}" "$1" && mv -f "$1" "$ADB_KEYS" || { rm -f "$1"; return 1; }
  restorecon "$ADB_KEYS" 2>/dev/null; return 0
}
adb_repair_dir() { # the ADB key folder: owner system:shell (else 1000:2000), mode 2750, label; fails if owner or mode can't be set
  d_=${ADB_KEYS%/*}
  mkdir -p "$d_" 2>/dev/null || return 1
  chown system:shell "$d_" 2>/dev/null || chown 1000:2000 "$d_" 2>/dev/null || return 1
  chmod 2750 "$d_" 2>/dev/null || return 1
  restorecon "$d_" 2>/dev/null || chcon u:object_r:adb_keys_file:s0 "$d_" 2>/dev/null || true
}
adb_build() { # fingerprint-to-leave-out|"" extra-lines|"": $ADB_KEYS.gw.tmp
  n_=0; b_=0
  # Panels set up before 1.1.5 never ran firstboot's folder setup: repair the folder here too. Best effort: a folder
  # that can't be repaired mustn't keep a removed key in the list. adb_allow, which adds one, insists on it.
  mkdir -p "${ADB_KEYS%/*}" || return 1
  adb_repair_dir || say "adb: couldn't repair the key folder"
  { if [ -f "$ADB_KEYS" ]; then
      while IFS= read -r bk_ || [ -n "$bk_" ]; do
        [ -n "$1" ] && [ "$(adb_fp "$bk_")" = "$1" ] && continue
        printf '%s\n' "$bk_" || b_=1; n_=$((n_ + 1))
      done < "$ADB_KEYS"
    fi
    if [ -n "$2" ]; then printf '%s\n' "$2" || b_=1; n_=$((n_ + $(printf '%s\n' "$2" | grep -c ''))); fi
  } > "$ADB_KEYS.gw.tmp" && [ $b_ = 0 ] && [ "$(grep -c '' "$ADB_KEYS.gw.tmp")" = "$n_" ] ||
    { rm -f "$ADB_KEYS.gw.tmp"; return 1; }
}
# <allow|remove> <fingerprint>: a frame whose adbd needs the computers in another file too redefines this after sourcing
# the library. `remove` runs before the key leaves $ADB_KEYS, `allow` once it is in there. A failure is the answer.
adb_changed() { return 0; }
adb_revoked() { [ -n "$1" ] && grep -qxF "$1" "$ADB_REVOKED" 2>/dev/null; }
adb_revoke() { # fingerprint add|drop: the record of installer keys removed on Manage
  { grep -vxF "$1" "$ADB_REVOKED" 2>/dev/null; [ "$2" != add ] || echo "$1"; } > "$ADB_REVOKED.tmp" &&
    if [ "$2" = add ]; then grep -qxF "$1" "$ADB_REVOKED.tmp"; else ! grep -qxF "$1" "$ADB_REVOKED.tmp"; fi &&
    chmod 600 "$ADB_REVOKED.tmp" && mv -f "$ADB_REVOKED.tmp" "$ADB_REVOKED" || { rm -f "$ADB_REVOKED.tmp"; return 1; }
}
adb_restore() { # once per start: boot image keys missing from $ADB_KEYS go back, unless removed on Manage
  # First the key folder, whatever keys are missing: a frame bundle doesn't update the boot image's loader, which repairs it too.
  adb_repair_dir || say "adb: couldn't repair the key folder"
  [ -s "$BOOT/glassworks_adb_keys" ] || return 0
  rs_=""
  while IFS= read -r bk_ || [ -n "$bk_" ]; do
    bf_=$(adb_fp "$bk_") || continue
    adb_has "$bf_" || adb_revoked "$bf_" || rs_="$rs_$(adb_line "$bk_")
"
  done < "$BOOT/glassworks_adb_keys"
  [ -n "$rs_" ] || return 0
  adb_build "" "${rs_%?}" && adb_write "$ADB_KEYS.gw.tmp" && say "adb: the installer's key is back in the adb key list" || say "adb: couldn't put the installer's key back"
}
adb_heard() { # one line of logcat (-v epoch) from AdbDebuggingManager
  case "$1" in *"Received public key: "*|*"Received connected key message: "*) ;; *) return 0 ;; esac
  l_=${1#"${1%%[! ]*}"}; t_=${l_%%.*}; ms_=${l_%% *}; ms_=${ms_#*.}; l_=${l_#* }; l_=${l_#"${l_%%[! ]*}"}; p_=${l_%% *}
  case "$t_" in ''|*[!0-9]*) return 0 ;; esac
  case "$ms_" in [0-9][0-9][0-9]) ;; *) ms_=000 ;; esac
  [ "$p_" = "$(pidof system_server 2>/dev/null)" ] || return 0
  case "$1" in
    *"Received connected key message: "*)
      f_=$(adb_fp "$(printf '%s' "${1#*Received connected key message: }" | tr -d '\r')") || return 0
      adb_answered "$f_"
      return 0 ;;
  esac
  nk_=$(printf '%s' "${1#*Received public key: }" | tr -d '\r')
  f_=$(adb_fp "$nk_") || return 0
  nk_=$(adb_line "$nk_")
  [ $(( $(date +%s) - t_ )) -le "$ADB_TTL" ] || return 0
  adb_has "$f_" && return 0
  if [ -f "$ADB_ONCE" ]; then
    while read -r ot_ of_; do
      [ "$of_" = "$f_" ] || continue
      case "$ot_" in [0-9]*.[0-9][0-9][0-9]) ;; *) continue ;; esac
      { [ "$t_" -lt "${ot_%.*}" ] || { [ "$t_" = "${ot_%.*}" ] && [ "1$ms_" -le "1${ot_#*.}" ]; }; } 2>/dev/null && return 0
    done < "$ADB_ONCE"
  fi
  ( umask 077; printf '%s %s %s\n' "$t_.$ms_" "$f_" "$nk_" > "$ADB_ASK.tmp" ) && mv -f "$ADB_ASK.tmp" "$ADB_ASK" || return 0
  printf '%s %s %s\n' "$t_" "$f_" "$nk_" | adb_put adb-asking
  say "adb: a computer is asking to connect"
}
adb_timeout() { # turn off Android's 7-day adb authorization timeout
  v_=$(timeout ${GWA_ADB_SETTINGS_TIMEOUT:-10} settings get global adb_allowed_connection_time 2>/dev/null | tr -d '\r') || return 1
  [ "$v_" = 0 ] && return 0
  timeout ${GWA_ADB_SETTINGS_TIMEOUT:-10} settings put global adb_allowed_connection_time 0 >/dev/null 2>&1 || return 1
  [ "$(timeout ${GWA_ADB_SETTINGS_TIMEOUT:-10} settings get global adb_allowed_connection_time 2>/dev/null | tr -d '\r')" = 0 ] || return 1
  say "adb: Android's 7-day adb key timeout turned off (was ${v_:-unset})"
}
adb_start() { # background follower: disables 7-day timeout (Android 10+), watches $ADB_LOG_TAG log lines
  adb_say starting
  parent_=$$
  ( ADB_BY=-follower
    adb_nap() { n_=$1; while [ $n_ -gt 0 ]; do kill -0 "$parent_" 2>/dev/null || exit 0; sleep 1; n_=$((n_ - 1)); done; }
    if [ "${ADB_HAS_TIMEOUT:-1}" = 1 ]; then
      i_=0
      until adb_timeout; do
        i_=$((i_ + 1)); [ $i_ -ge ${GWA_ADB_TRIES:-20} ] && { adb_say "error Android's adb key timeout couldn't be turned off"; break; }
        adb_nap ${GWA_ADB_RETRY:-30}
      done
      [ $i_ -lt ${GWA_ADB_TRIES:-20} ] && adb_say ok
    else
      adb_say ok
    fi
    from_=time
    while kill -0 "$parent_" 2>/dev/null; do
      fs_=$(date +%s)
      if [ $from_ = time ]; then ft_="$((fs_ - ADB_TTL)).000"; else ft_=1; fi
      logcat -b system -v epoch -T "$ft_" -s "${ADB_LOG_TAG}:D" 2>/dev/null |
        while IFS= read -r l_; do kill -0 "$parent_" 2>/dev/null || exit 0; adb_heard "$l_"; done
      [ $(( $(date +%s) - fs_ )) -lt 5 ] && from_=newest
      adb_nap ${GWA_ADB_RETRY:-30}
    done ) &
  ADB_PID=$!
}
adb_stop() { alive "$ADB_PID" && { pkill -P "$ADB_PID" 2>/dev/null; kill "$ADB_PID"; }; ADB_PID=""; }
adb_answer() { printf '%s %s %s\n' "$1" "$2" "$3" | adb_put adb-result; say "adb: $2: $3"; }
adb_request() { # one request from the app, if present
  take_app_file "$APP_ADB_REQ" max:128 "$DIR/adb-request" move; r_=$?
  [ $r_ = 1 ] && return 0
  [ $r_ = 2 ] && { [ "$WHY" = "$ADB_WHY" ] || say "adb: request refused: $WHY"; ADB_WHY=$WHY; return 0; }
  ADB_WHY=""
  read -r id_ op_ arg_ _ < "$DIR/adb-request"; rm -f "$DIR/adb-request"
  case "$id_" in ''|*[!0-9a-z]*) say "adb: request refused: bad id"; return 0 ;; esac
  [ ${#id_} -le 32 ] || { say "adb: request refused: bad id"; return 0; }
  age_=$(( $(date +%s) - TAKE_MTIME ))
  [ $age_ -le 120 ] || { adb_answer "$id_" error "too old (${age_} s), ignored"; return 0; }
  case "$op_" in
    allow|once|remove)
      case "$arg_" in [0-9A-F][0-9A-F]:*) ;; *) adb_answer "$id_" error "not a fingerprint"; return 0 ;; esac
      [ ${#arg_} = 47 ] && [ -z "$(printf '%s' "$arg_" | tr -d '0-9A-F:')" ] || { adb_answer "$id_" error "not a fingerprint"; return 0; }
      case "$op_" in
        allow) adb_allow "$id_" "$arg_" ;;
        once) adb_allow "$id_" "$arg_" once ;;
        remove) adb_remove "$id_" "$arg_" ;;
      esac
      adb_list force ;;
    net-on)
      adb_net_enable "$id_" "$arg_" ;;
    net-off)
      adb_net_disable "$id_" ;;
    *)
      adb_answer "$id_" error "unknown request" ;;
  esac
}
adb_focus() {
  fo_=$(timeout 5 dumpsys window displays 2>/dev/null | grep -m1 'mCurrentFocus=')
  [ -n "$fo_" ] || fo_=$(timeout 5 dumpsys window 2>/dev/null | grep -m1 'mCurrentFocus=')
  printf '%s' "$fo_"
}
adb_dialog_want() { ( umask 077; printf '%s %s 0\n' "$(date +%s)" "$1" > "$ADB_DLG" ); }
adb_dialog_close() {
  read -r dt_ df_ dn_ < "$ADB_DLG" 2>/dev/null || return 0
  case "$dt_$dn_" in ''|*[!0-9]*) rm -f "$ADB_DLG"; return 0 ;; esac
  [ $(( $(date +%s) - dt_ )) -le "$ADB_TTL" ] || { rm -f "$ADB_DLG"; return 0; }
  [ -s "$ADB_ASK" ] && { rm -f "$ADB_DLG"; return 0; }
  timeout 5 dumpsys power 2>/dev/null | grep -q 'mWakefulness=Awake' || return 0
  case "$(adb_focus)" in *"$ADB_DIALOG}"*) ;; *) rm -f "$ADB_DLG"; return 0 ;; esac
  [ "$dn_" -lt 3 ] || { rm -f "$ADB_DLG"; say "adb: Android's dialog is still open"; return 0; }
  timeout 5 input keyevent 4 >/dev/null 2>&1
  printf '%s %s %s\n' "$dt_" "$df_" $((dn_ + 1)) > "$ADB_DLG"
}
adb_allow() { # id fingerprint [once] (IAdbManager tx 1 on Android 10+; IUsbManager tx 17 on Android 8.1)
  if ! read -r atm_ af_ ak_ < "$ADB_ASK" 2>/dev/null; then adb_answer "$1" error "none-asking"; return 0; fi
  case "$atm_" in [0-9]*.[0-9][0-9][0-9]) ;; *) adb_answer "$1" error "none-asking"; return 0 ;; esac
  at_=${atm_%.*}
  case "$at_" in ''|*[!0-9]*) adb_answer "$1" error "none-asking"; return 0 ;; esac
  [ $(( $(date +%s) - at_ )) -le "$ADB_TTL" ] || { adb_answer "$1" error "none-asking"; return 0; }
  [ "$af_" = "$2" ] || { adb_answer "$1" error "changed"; return 0; }
  if adb_has "$2"; then
    adb_revoked "$2" && adb_revoke "$2" drop
    adb_changed allow "$2" || { adb_answer "$1" error "couldn't pass the key on to adb"; return 0; }
    adb_answered "$2"; adb_answer "$1" ok "already"; adb_dialog_want "$2"; return 0
  fi
  if [ "$3" = once ]; then
    timeout 10 service call "$ADB_SVC" "$ADB_ALLOW_TX" i32 0 s16 "$ak_" >/dev/null 2>&1 || { adb_answer "$1" error "Android's allowDebugging call failed"; return 0; }
    now_=$(date +%s)
    ( umask 077; { while read -r ot_ of_; do
        case "$ot_" in [0-9]*.[0-9][0-9][0-9]) ;; *) continue ;; esac
        [ "$of_" != "$2" ] && [ $((now_ - ${ot_%.*})) -le "$ADB_TTL" ] && printf '%s %s\n' "$ot_" "$of_"
      done < "$ADB_ONCE" 2>/dev/null; printf '%s %s\n' "$atm_" "$2"; } > "$ADB_ONCE.tmp" && mv -f "$ADB_ONCE.tmp" "$ADB_ONCE" )
    adb_answered "$2"
    adb_answer "$1" ok "once"; adb_dialog_want "$2"; return 0
  fi
  timeout 10 service call "$ADB_SVC" "$ADB_ALLOW_TX" i32 1 s16 "$ak_" >/dev/null 2>&1 || say "adb: Android's allowDebugging call failed"
  sleep ${GWA_ADB_SETTLE:-2}
  if ! adb_has "$2"; then
    adb_repair_dir || { adb_answer "$1" error "couldn't repair the adb key folder"; return 0; }
    adb_build "" "$ak_" && adb_write "$ADB_KEYS.gw.tmp" ||
      { adb_answer "$1" error "couldn't write the adb key list"; return 0; }
  fi
  if ! adb_has "$2"; then adb_answer "$1" error "the key isn't in the adb key list after writing it"; return 0; fi
  adb_revoked "$2" && { adb_revoke "$2" drop || say "adb: couldn't clear the installer key's removal"; }
  adb_changed allow "$2" || { adb_answer "$1" error "couldn't pass the key on to adb"; return 0; }
  adb_answered "$2"
  adb_answer "$1" ok "allowed"; adb_dialog_want "$2"
}
adb_remove() { # id fingerprint
  adb_has "$2" || { adb_answer "$1" error "not-listed"; return 0; }
  if adb_installer "$2"; then adb_revoke "$2" add || { adb_answer "$1" error "couldn't record the removal"; return 0; }; fi
  adb_changed remove "$2" || { adb_answer "$1" error "couldn't take the key away from adb"; return 0; }
  adb_build "$2" "" && adb_write "$ADB_KEYS.gw.tmp" || { adb_answer "$1" error "couldn't write the adb key list"; return 0; }
  if adb_has "$2"; then adb_answer "$1" error "the key is still in the adb key list"; return 0; fi
  adb_answer "$1" ok "removed"
}

adb_sleep() { # sleep up to $1 seconds (default ${GWA_SLEEP:-5}), waking within 1s when an app ADB request arrives
  s_=${1:-${GWA_SLEEP:-5}}
  case "$s_" in
    ''|0) return 0 ;;
    *[!0-9]*) gw_sleep "$s_"; return 0 ;;
  esac
  if [ "$s_" -le 1 ]; then gw_sleep "$s_"; return 0; fi
  req_="$APP_DATA/files/$APP_ADB_REQ"
  while [ "$s_" -gt 0 ]; do
    [ -e "$req_" ] && return 0
    gw_sleep 1
    s_=$((s_ - 1))
  done
}

loops_stop() { tz_stop; portal_stop; adb_stop; }

# Only act on full shutdown or reboot, never an ordinary restart, userspace reboot, or a
# sys.powerctl value already latched before this agent started. Residual edge case: on
# Android 11 init publishes sys.powerctl before validating a bootloader message, so a
# reboot that aborts after startup leaves it set and a later SIGTERM would kill magiskd
# (losing su until the next reboot; ordinary ctl.restart uses SIGKILL and bypasses TERM).
gw_is_shutdown() {
  pctl_=$(getprop sys.powerctl 2>/dev/null)
  if [ -n "${GW_POWERCTL_START:-}" ] && [ "$pctl_" = "$GW_POWERCTL_START" ]; then return 1; fi
  case "$pctl_" in
    reboot,userspace|reboot,userspace,*) return 1 ;;
    reboot|reboot,*|shutdown|shutdown,*) return 0 ;;
    *) return 1 ;;
  esac
}

# init sends TERM to the service group on shutdown. gw_is_shutdown (getprop sys.powerctl)
# and any foreground command running before TERM arrives (or zr_stop on NSPanels) precede
# the outer timeout. Inside the timeout, the helper is bounded to 2 s total (0.5 s uptime
# cap for magiskd exit plus one final look, 1 s per umount).
gw_shutdown() {
  gw_is_shutdown || return 0
  [ -x "$OV_MAGISK_BB" ] || return 0
  mpath_=${GW_MAGISK_PATH:-${BOOT:-}}
  "$OV_MAGISK_BB" timeout -s KILL 2 /system/bin/sh -s -- "$OV_MAGISK_BB" "$OV_MOD_ID" "$OV_PART_DIR" "$OV_ENTRIES" "${OV_FLAT:-}" "$mpath_" "${GW_KMSG:-/dev/kmsg}" "${ANIM_DST:-}" <<'SHUTDOWN' 2>/dev/null
bb=$1
module=$2
part=$3
entries=$4
flat=$5
mpath=${6%/}
kmsg=$7
anim=$8
case "$mpath" in /*) ;; *) mpath="" ;; esac
case "$anim" in /*) ;; *) anim="" ;; esac
proc=/proc
data_root=/data
dst_root=""
uptime_ms() {
  "$bb" awk '{printf "%.0f", $1*1000}' "$proc/uptime" 2>/dev/null
}
t0_ms=$(uptime_ms)
case "$t0_ms" in ''|*[!0-9]*) t0_ms=0 ;; esac
klog() {
  now_ms=$(uptime_ms)
  case "$now_ms" in ''|*[!0-9]*) now_ms=$t0_ms ;; esac
  dt_ms=$("$bb" awk -v a="$t0_ms" -v b="$now_ms" 'BEGIN{d=b-a; if(d<0)d=0; printf "%.0f", d}' 2>/dev/null)
  case "$dt_ms" in ''|*[!0-9]*) dt_ms=0 ;; esac
  echo "glassworks_agent: shutdown $1 elapsed_ms=$dt_ms" >> "$kmsg" 2>/dev/null || :
}
ns=$(readlink "$proc/self/ns/mnt") && [ -n "$ns" ] && [ "$ns" = "$(readlink "$proc/1/ns/mnt")" ] || {
  klog "killed=0 gone=0 skipped=0 plain=0 lazy=0 reason=ns"
  exit 0
}
mi=$proc/self/mountinfo
dev=$("$bb" awk '$5=="/data" && $4=="/" {print $3}' "$mi") || dev=""
case "$dev" in ''|*[!0-9:]*)
  klog "killed=0 gone=0 skipped=0 plain=0 lazy=0 reason=data_dev"
  exit 0 ;;
esac
data_st=$(stat -Lc '%d' "$data_root" 2>/dev/null) || data_st=""
case "$data_st" in ''|*[!0-9]*)
  klog "killed=0 gone=0 skipped=0 plain=0 lazy=0 reason=data_stat"
  exit 0 ;;
esac

# A bind's root in mountinfo is relative to the filesystem, not to /data. Match only the
# bundle bootanimation on this frame's configured destination and the frame's own overlay
# layout (including //deleted after ov_apply swaps/removes an overlay before restart).
# Skip stacks and anything with child mounts.
owned() {
  "$bb" awk -v dev="$dev" -v mod="$module" -v part="$part" -v entries="$entries" -v flat="$flat" -v anim="$anim" '
    BEGIN { n=split(entries,e," ") }
    { paths[$5]++ }
    $3==dev {
      root=$4; del=0
      if (sub(/\/\/deleted$/, "", root)) del=1
      if (anim != "" && root == "/glassworks/bundle/current/bootanimation.zip" && $5 == anim) { own[$5]=root; isdel[$5]=del }
      for (i=1;i<=n;i++) {
        split(e[i],pair,":")
        name=pair[2]
        if (name !~ /^[A-Za-z0-9_]+$/) continue
        base="/" part "/" name
        apk=base (flat==1 ? "" : "/" name) ".apk"
        if (root=="/adb/modules/" mod apk) p=apk
        else if (flat!=1 && root=="/adb/modules/" mod base) p=base
        else continue
        if ($5==p || $5==substr(p,8)) { own[$5]=root; isdel[$5]=del }
      }
    }
    END {
      for (t in own) {
        if (paths[t]!=1) continue
        child=0
        for (u in paths) if (index(u,t "/")==1) child=1
        if (child) continue
        print split(t,a,"/"),isdel[t],own[t],t
      }
    }' "$mi"
}

verify_owned() {
  owned | grep -Fxq "$1 $2 $3 $4" || return 1
  [ ! -L "$dst_root$4" ] && [ ! -L "$data_root$3" ] || return 1
  dst_id=$(stat -Lc '%d:%i' "$dst_root$4" 2>/dev/null) || return 1
  [ "${dst_id%%:*}" = "$data_st" ] || return 1
  case "$3" in
    "/adb/modules/$module/"*) is_ov=1 ;;
    *) is_ov=0 ;;
  esac
  if [ "$2" = 0 ] && [ -e "$data_root$3" ]; then
    src_id=$(stat -Lc '%d:%i' "$data_root$3" 2>/dev/null) || return 1
    if [ "$src_id" != "$dst_id" ]; then
      # ov_apply can replace an overlay APK in place before a restart; allow only our
      # configured module when both ends still resolve on /data's device.
      [ "$is_ov" = 1 ] && [ "${src_id%%:*}" = "$data_st" ] || return 1
    fi
  elif [ "$is_ov" != 1 ] && [ "$2" != 1 ]; then
    return 1
  fi
  return 0
}

is_magiskd() {
  p_=$1
  [ -n "$mpath" ] || return 1
  case "$p_" in ''|*[!0-9]*) return 1 ;; esac
  [ "$p_" -gt 1 ] && [ "$p_" != "$$" ] || return 1
  [ "$(cat "$proc/$p_/comm" 2>/dev/null)" = magiskd ] || return 1
  "$bb" awk '
    $1=="PPid:" && $2=="1" && NF==2 { ppid=1 }
    $1=="Uid:" && $2=="0" && $3=="0" && $4=="0" && $5=="0" && NF==5 { uid=1 }
    END { exit !(ppid && uid) }
  ' "$proc/$p_/status" 2>/dev/null || return 1
  exe_=$(readlink "$proc/$p_/exe" 2>/dev/null) || return 1
  [ "$exe_" = "$mpath/magisk" ] || [ "$exe_" = "$mpath/magisk64" ] || [ "$exe_" = "$mpath/magisk32" ]
}

# Stop strictly confirmed magiskd with SIGKILL first: Magisk v31.1 blocks all catchable
# signals (SigSet::all()), so SIGTERM never exits; never call magisk --stop (unmounts all
# modules). The agent runs directly under init (not su), so stopping magiskd cannot cut off
# our unmounts. Unconfirmed/foreign candidates are skipped; if a daemon lingers past 0.5 s,
# log gone<killed and still proceed to unmount our own binds.
pids=$(pidof magiskd 2>/dev/null) || pids=""
kill_pids=""
killed=0
skipped=0
for p in $pids; do
  case " $kill_pids " in *" $p "*) continue ;; esac
  if is_magiskd "$p"; then
    if "$bb" kill -KILL "$p" 2>/dev/null; then
      kill_pids="$kill_pids $p"
      killed=$((killed + 1))
    else
      skipped=$((skipped + 1))
    fi
  else
    skipped=$((skipped + 1))
  fi
done

alive=0
if [ "$killed" -gt 0 ]; then
  t_kill=$(uptime_ms)
  case "$t_kill" in ''|*[!0-9]*) t_kill=$t0_ms ;; esac
  i=0
  while [ "$i" -lt 10 ]; do
    alive=0
    for p in $kill_pids; do
      is_magiskd "$p" && alive=$((alive + 1))
    done
    [ "$alive" -eq 0 ] && break
    now_ms=$(uptime_ms)
    case "$now_ms" in ''|*[!0-9]*) break ;; esac
    "$bb" awk -v a="$t_kill" -v b="$now_ms" 'BEGIN{exit !(b - a >= 500)}' 2>/dev/null && break
    "$bb" sleep 0.05 2>/dev/null || break
    i=$((i + 1))
  done
  if [ "$alive" -ne 0 ]; then
    alive=0
    for p in $kill_pids; do
      is_magiskd "$p" && alive=$((alive + 1))
    done
  fi
fi
gone=$((killed - alive))

# Try plain umount first on our verified binds (deepest first); fall back to umount -l only
# when plain umount fails (expected on an ro overlay APK still mapped by an exiting app
# during init's SIGTERM window; init's FindPartitionsToUmount skips ro mounts, so detaching
# lets the superblock close cleanly once those processes exit). Re-verify ownership right
# before both plain and lazy umount so a replacement or stacked mount is never detached.
plain=0
lazy=0
umount_err=0
list=$(owned | sort -rn)
if [ -n "$list" ]; then
  while read -r depth del src dst; do
    verify_owned "$depth" "$del" "$src" "$dst" || continue
    if "$bb" timeout -s KILL 1 umount "$dst"; then
      plain=$((plain + 1))
    else
      verify_owned "$depth" "$del" "$src" "$dst" || continue
      if "$bb" timeout -s KILL 1 umount -l "$dst"; then
        lazy=$((lazy + 1))
      else
        umount_err=$((umount_err + 1))
        continue
      fi
    fi
  done <<MOUNTS
$list
MOUNTS
fi

if [ "$umount_err" -ne 0 ]; then
  klog "killed=$killed gone=$gone skipped=$skipped plain=$plain lazy=$lazy umount_err=$umount_err"
else
  klog "killed=$killed gone=$gone skipped=$skipped plain=$plain lazy=$lazy"
fi
SHUTDOWN
}

gw_agent_term() {
  if ! gw_is_shutdown; then
    trap - TERM
    kill -TERM "$$"
    exit 143
  fi
  trap '' TERM INT
  gw_shutdown
  exit 0
}

# Both dash and mksh defer traps during foreground commands. wait is interruptible.
gw_sleep() {
  sleep "$1" &
  wait "$!" || :
}
