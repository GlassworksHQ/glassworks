#!/system/bin/sh
# glassworks_agent: the Shelly Wall Display XL's frame agent (docs/frame-agent.md), the root-side service that does
# what the app can't: keep the owner's time zone, publish the Bluetooth adapter's address, send the setup hotspot's
# DNS and web to the app's portal, and put Glassworks' resource overlays on /product (the setup hotspot's name, and
# the boot screen's "Glassworks is starting…"). It decides nothing: the app asks, the agent applies and reports.
#
# Runs in the glassworks_agent slot (frames/shelly-wall-display-xl/tools/root/glassworks.rc: root, u:r:su:s0, started
# at boot_completed, never exits). glassworks_loader.sh runs this file from the signed frame bundle (services/agent.sh)
# or the boot image's copy, and passes GW_BOOT, GW_BUNDLE, GW_SOURCE and GW_DEV.
#
# The names are the S1 frame loader's (contract 5, frames/aqara-s1-plus/docs/radio.md), so the app's agent code reads
# the same words on both frames; there is no radio here. The app: dev.glassworks.shelly_xl
# (frames/shelly-wall-display-xl/android, ShellyXlAgent).
#
#   sys.glassworks.agent.version   1, this agent's contract (set at start: the app's version() and time-zone discovery)
#   sys.glassworks.agent.source    "boot[ (why)]" | "bundle <frame version>" | "dev"
#   time-zone          persist.glassworks.timezone (an Olson id, "(off)" or "") -> sys.glassworks.timezone.status
#                      "<ok|error|none> [<id>][: detail]"
#   bluetooth-address  $PUB_DIR/bluetooth-address (root 0644), once Android knows a real address. Never logged
#   hotspot-portal     sys.glassworks.portal.status "off" | "on <iface>" | "error: <why>"
#   hotspot-name       persist.glassworks.hotspot_name ("android" undoes) -> sys.glassworks.hotspot_name.status
#                      "glassworks" | "android" | "<either> after a restart" | "android: <why>" | "error: <why>"
#
# Threat model: SELinux is permissive on the XL's stock firmware (frames/shelly-wall-display-xl/research/hardware.md),
# so any app may set these properties. The agent takes no file or code from them: the overlays come only from the
# signed frame bundle (or a root-made developer copy), the time zone is checked to be an Olson id, and the hotspot
# name's property can only give Android's own name back.
#
# Off-device tests: frames/shelly-wall-display-xl/tools/root/test/run.sh. The GWA_* variables are for them only.
CONTRACT=1
BOOT=${GW_BOOT:-${0%/*}}
DIR=${GWA_DIR:-/data/glassworks/agent}     # root 0700: stages and developer copies
PUB_DIR=${GWA_PUB:-/data/glassworks-pub}   # root 0755, app-readable
APP_DATA=${GWA_APP_DATA:-/data/data/dev.glassworks.shelly_xl}
VERIFY=${GWA_VERIFY:-$BOOT/glassworks_verify}
RBUNDLE=${GW_BUNDLE:-}
SOURCE=${GW_SOURCE:-boot}
DEV=${GW_DEV:-}
APP_UID=""; TAKE_MTIME=0

say() { log -t glassworks_agent "$*" 2>/dev/null; }
setp() { # name value: setprop refuses values over 91 bytes (PROP_VALUE_MAX) and keeps the old one
  v_=$2; [ ${#v_} -gt 91 ] && v_="$(printf '%.88s' "$v_")..."
  setprop "$1" "$v_"
}
alive() { [ -n "$1" ] && kill -0 "$1" 2>/dev/null; }
ipt() { f_=$1; shift; if [ "$f_" = 6 ]; then ip6tables -w 5 "$@"; else iptables -w 5 "$@"; fi; }

for d_ in "${DIR%/*}" "$DIR"; do
  [ -L "$d_" ] && rm -f "$d_"
  [ -d "$d_" ] || mkdir -p "$d_"
  chown root:root "$d_" 2>/dev/null; chmod 700 "$d_" 2>/dev/null
done

setprop sys.glassworks.agent.version $CONTRACT
setp sys.glassworks.agent.source "$SOURCE"

# --- time zone ------------------------------------------------------------------------------------
# Keeps the owner's zone: persist.glassworks.timezone (the installer or the app sets it) is applied with
# `service call alarm 3 s16 <id>` (AlarmManager.setTimeZone) whenever persist.sys.timezone differs, every 5 s for the
# first 10 minutes, then every 15 s. Nothing chosen: the agent keeps no zone ("none"); "(off)": the same, said so.
# A zone Android refuses is reported once and not tried again until the wanted zone changes. Unlike the S1's agent it
# adopts no zone by itself: nothing on the XL is known to reset it (not yet tried on a panel).
TZ_PROP=persist.glassworks.timezone
TZ_STATUS=sys.glassworks.timezone.status
TZ_PID=""; TZ_BAD=""; TZ_SHOWN=""
tz_valid() { # an Olson id: letters/digits/_+- in up to 3 /-separated parts, or UTC/GMT forms
  case "$1" in ""|/*|*/|*//*|*[!A-Za-z0-9_+/-]*) return 1 ;; esac
  [ ${#1} -le 64 ] && [ "$(echo "$1" | tr -cd / | wc -c)" -le 2 ]
}
tz_say() { [ "$1" = "$TZ_SHOWN" ] && return 0; TZ_SHOWN=$1; setp $TZ_STATUS "$1"; say "time zone: $1"; }
tz_check() {
  want_=$(getprop $TZ_PROP); have_=$(getprop persist.sys.timezone)
  case "$want_" in
    "") tz_say "none: no time zone chosen"; return 0 ;;
    "(off)") tz_say "none: off"; return 0 ;;
  esac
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

# --- addresses as /proc/net prints them (the portal) -----------------------------------------------------------
PROC_NET=${GWA_PROC_NET:-/proc/net}
hex_ip4() { # 8 hex digits as /proc/net/tcp prints them (little-endian, as this panel is) -> dotted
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

# --- the setup hotspot's captive portal (#197) -------------------------------------------------
# A phone that joins the panel's setup hotspot should open the setup page by itself, as on hotel Wi-Fi.
# Phones show that page when their connectivity check (iOS: http://captive.apple.com/hotspot-detect.html,
# Android: http://connectivitycheck.gstatic.com/generate_204) gets a redirect. Android 10's local-only
# hotspot hands out the AP's address as DNS (DHCP, and RDNSS in the RA), served by netd's dnsmasq with no
# upstream: nothing resolves, so no phone ever sees a portal (docs/research/setup-hotspot-portal-and-name.md).
# The app answers instead, but it can't bind ports below 1024. While the hotspot is up it runs a DNS
# responder on udp:$PORTAL_DNS (every name -> the AP) and a redirect to its setup page on tcp:$PORTAL_HTTP,
# bound to the AP's own addresses only. This loop sends the hotspot's udp:53 and tcp:80 to them (nat
# PREROUTING, chain $PORTAL_CHAIN).
# The rules exist only while all of these hold, checked every $PORTAL_EVERY s, and go within that time
# once one stops: hostapd runs (Android 10 runs it only for an AP), the kiosk's uid owns a udp socket on
# :$PORTAL_DNS and a listening tcp socket on :$PORTAL_HTTP bound to one IPv4 address, and that address is on a
# Wi-Fi interface. They match only packets that come in on that interface, from its subnet, addressed
# to the panel's own address there, so nothing on any other network can match them. No input but the
# kernel's socket tables; another app can at most point the hotspot's DNS at the kiosk's own sockets.
# IPv6: when the kiosk also has a udp socket on :$PORTAL_DNS at one IPv6 address, udp:53 to that address
# goes there too (the RA's RDNSS). Status: sys.glassworks.portal.status = "off" | "on <iface>" | "error: ...".
# The loop runs in every radio mode (also after "giving up") and starts with the agent, which first
# removes whatever an earlier run left.
PORTAL_DNS=8053
PORTAL_HTTP=8098
PORTAL_CHAIN=GWPORTAL
PORTAL_PROP=sys.glassworks.portal.status
PORTAL_EVERY=${GWA_PORTAL_SLEEP:-2}
PORTAL_STATE=""; PORTAL_SHOWN=""; PORTAL_PID=""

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

# the rules' lines in iptables-save's order: family iface v4 prefix [v6]
ip6_canon() { # an IPv6 address, short (2001:db8::1) or full -> 8 groups, lower case, no leading zeros (as hex_ip6)
  c_=$(printf '%s' "${1%%/*}" | tr 'A-F' 'a-f')
  case "$c_" in *::*) l6_=${c_%%::*}; r6_=${c_#*::} ;; *) l6_=$c_; r6_=- ;; esac
  o6_=""; n6_=0; ro6_=""
  for g_ in $(printf '%s' "$l6_" | tr ':' ' '); do o6_="$o6_:$(printf '%x' $((16#$g_)))"; n6_=$((n6_ + 1)); done
  if [ "$r6_" != - ]; then
    for g_ in $(printf '%s' "$r6_" | tr ':' ' '); do ro6_="$ro6_:$(printf '%x' $((16#$g_)))"; n6_=$((n6_ + 1)); done
    while [ "$n6_" -lt 8 ]; do o6_="$o6_:0"; n6_=$((n6_ + 1)); done
  fi
  echo "${o6_#:}$ro6_"
}
portal_rules() {
  if [ "$1" = 4 ]; then
    echo "-A $PORTAL_CHAIN -s $3/$4 -d $3/32 -i $2 -p udp -m udp --dport 53 -j DNAT --to-destination $3:$PORTAL_DNS"
    echo "-A $PORTAL_CHAIN -s $3/$4 -d $3/32 -i $2 -p tcp -m tcp --dport 80 -j DNAT --to-destination $3:$PORTAL_HTTP"
  elif [ -n "$5" ]; then
    echo "-A $PORTAL_CHAIN -d $5/128 -i $2 -p udp -m udp --dport 53 -j DNAT --to-destination [$5]:$PORTAL_DNS"
  fi
}
ip4_net() { # a.b.c.d prefix -> the network address (192.168.43.1 24 -> 192.168.43.0), as iptables-save prints -s
  in_=$2; ir_=""
  for io_ in $(printf '%s' "$1" | tr '.' ' '); do
    if [ "$in_" -ge 8 ]; then im_=255; in_=$((in_ - 8)); elif [ "$in_" -gt 0 ]; then im_=$(( (255 << (8 - in_)) & 255 )); in_=0; else im_=0; fi
    ir_="$ir_.$((io_ & im_))"
  done
  echo "${ir_#.}"
}
portal_save() { if [ "$1" = 6 ]; then ip6tables-save -t nat; else iptables-save -t nat; fi; }
# The XL's stock RK3566 kernel has CONFIG_IP_NF_NAT=y and no CONFIG_IP6_NF_NAT, so ip6tables' nat table does not
# exist. Skip family 6 when /proc/net/ip6_tables_names is readable and omits "nat" (or GWA_IP6_NAT=0 in tests).
portal_has_nat6() {
  [ "${GWA_IP6_NAT:-}" = 0 ] && return 1
  [ "${GWA_IP6_NAT:-}" = 1 ] && return 0
  [ ! -r /proc/net/ip6_tables_names ] || grep -qx nat /proc/net/ip6_tables_names 2>/dev/null
}
portal_families() { if portal_has_nat6; then echo "4 6"; else echo "4"; fi; }

# The rules for family $1 are in place for "$2": as many DNAT rules as wanted, each to the right address
# and port on the right interface, and exactly one jump.
portal_ok() {
  s_=$(portal_save $1) || return 1
  set -- $1 $2
  n_=$(portal_rules "$@" | grep -c .)
  [ "$(printf '%s\n' "$s_" | grep -c "^-A $PORTAL_CHAIN ")" = "$n_" ] || return 1
  if [ "$1" = 4 ]; then
    # the source match too: the hotspot's subnet now, as written ($3/$4) or as iptables-save prints it (the
    # network, 192.168.43.0/24), so a rule for another subnet or prefix is rebuilt
    net_=$(ip4_net "$3" "$4")
    for p_ in $PORTAL_DNS $PORTAL_HTTP; do
      printf '%s\n' "$s_" | grep -qE "^-A $PORTAL_CHAIN -s ($3|$net_)/$4 -d $3/32 -i $2 .*--to-destination $3:$p_\$" || return 1
    done
  elif [ -n "$5" ]; then
    # ip6tables-save shortens the address (2001:db8::20): the -d match and the target are compared with the
    # kiosk's socket address in one form, so a rule for an address the hotspot no longer has is rebuilt
    l_=$(printf '%s\n' "$s_" | grep "^-A $PORTAL_CHAIN .*-i $2 .*--to-destination \[[0-9a-fA-F:]*\]:$PORTAL_DNS\$") || return 1
    d_=$(printf '%s\n' "$l_" | sed -n 's/.* -d \([0-9a-fA-F:]*\)\/128 .*/\1/p')
    t_=$(printf '%s\n' "$l_" | sed -n 's/.*--to-destination \[\([0-9a-fA-F:]*\)\]:.*/\1/p')
    w6_=$(ip6_canon "$5")
    [ -n "$d_" ] && [ "$(ip6_canon "$d_")" = "$w6_" ] && [ "$(ip6_canon "$t_")" = "$w6_" ] || return 1
  fi
  [ "$(printf '%s\n' "$s_" | grep -c "^-A PREROUTING .*-j $PORTAL_CHAIN\$")" = 1 ]
}

portal_clear() { # removes everything of ours, every supported family (one read each when there is nothing). 1 when a
  # table couldn't be read, or our chain is still there afterwards: the caller tries again on its next check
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
    # "off" only once both tables are seen clear; until then every check tries again
    if portal_clear; then PORTAL_STATE=off; portal_say off; else portal_say "error: the rules could not be removed yet"; fi
    return 0
  fi
  ok6_=1; portal_has_nat6 && ok6_=0
  if portal_ok 4 "$w_" && { [ $ok6_ = 1 ] || portal_ok 6 "$w_"; }; then
    # in place (also a new agent finding its predecessor's): kept as they are, no gap for the phones
    PORTAL_STATE=$w_; portal_say "on ${w_%% *}"
  else
    portal_clear
    if portal_set 4 "$w_" && { [ $ok6_ = 1 ] || portal_set 6 "$w_"; } && portal_ok 4 "$w_" && { [ $ok6_ = 1 ] || portal_ok 6 "$w_"; }; then
      PORTAL_STATE=$w_; portal_say "on ${w_%% *}"
    else
      # "off" only once the clear went through: else the next check, wanted or not, clears again
      if portal_clear; then PORTAL_STATE=off; else PORTAL_STATE=""; fi
      portal_say "error: iptables refused the rules"
    fi
  fi
}
portal_start() { # one check now (it also removes an earlier run's rules), then the loop
  portal_check
  parent_=$$
  ( while :; do
      sleep "$PORTAL_EVERY"
      if ! kill -0 "$parent_" 2>/dev/null; then
        # The agent is gone (init restarts it, and its first check clears too). Take the rules away now, and
        # if a table can't be read, try again for a minute: cleanup only, never portal_check, which could put
        # rules back. Bounded, so a loop that outlived its agent doesn't stay.
        i_=0; until portal_clear || [ $i_ -ge 30 ]; do sleep "$PORTAL_EVERY"; i_=$((i_ + 1)); done
        exit 0
      fi
      portal_check
    done ) &
  PORTAL_PID=$!
}
portal_stop() { alive "$PORTAL_PID" && kill "$PORTAL_PID"; PORTAL_PID=""; }

# --- Glassworks' resource overlays on /product -------------------------------------------------------------------
# Two static resource overlays (frames/shelly-wall-display-xl/tools/root/overlays, built by overlays/build.sh into the
# signed frame bundle):
#   hotspot-name.apk  com.android.wifi.resources' wifi_localhotspot_configure_ssid_default -> "Glassworks", so
#                     Android 11 names the setup hotspot Glassworks_NNNN instead of AndroidShare_NNNN
#   boot-strings.apk  framework-res' android_start_title / android_upgrading_title -> "Glassworks is starting…" /
#                     "Glassworks is updating…", over Shelly's own vendor overlay of the same strings
# Android loads a preinstalled overlay from /product/overlay at boot, so both go there through one Magisk module,
# which Magisk mounts at boot ($OV_MOD/system/product/overlay/<Name>/<Name>.apk). Nothing of Android's or Shelly's is
# written. Once per agent start: the module is made to hold exactly the overlays wanted, staged under $DIR and renamed
# in (same /data), or removed when none is wanted. Either takes effect at the next restart.
#   hotspot-name is wanted unless persist.glassworks.hotspot_name is "android" (the undo; any app may set it, which
#   can only give Android's name back); boot-strings whenever the bundle has it. An overlay comes from the running
#   frame bundle, or with the developer override from a root-made copy in $DIR.
OV_MODS=${GWA_MODULES:-/data/adb/modules}
OV_MOD=$OV_MODS/glassworks_xl_overlays
OV_STAGE=$DIR/overlays-module.new
OV_MAGISK_BB=${GWA_MAGISK_BB:-/data/adb/magisk/busybox}
OV_LIVE=${GWA_OV_LIVE:-/product/overlay}
HN_PROP=persist.glassworks.hotspot_name
HN_STATUS=sys.glassworks.hotspot_name.status
HN_PKG=dev.glassworks.shelly_xl.overlay.hotspotname

hn_say() { setp $HN_STATUS "$1"; say "hotspot name: $1"; }
ov_src() { # overlay file name -> where it comes from now, or nothing
  if [ -n "$DEV" ] && [ -f "$DIR/$1" ] && [ ! -L "$DIR/$1" ]; then echo "$DIR/$1"
  elif [ -n "$RBUNDLE" ] && [ -f "$RBUNDLE/$1" ]; then echo "$RBUNDLE/$1"
  elif [ -n "$BOOT" ] && [ -f "$BOOT/$1" ] && [ ! -L "$BOOT/$1" ]; then echo "$BOOT/$1"; fi
}
ov_name() { case "$1" in hotspot-name.apk) echo GlassworksHotspotName ;; boot-strings.apk) echo GlassworksBootStrings ;; esac; }
ov_apply() {
  rm -rf "$OV_STAGE"
  if [ -e "$OV_STAGE" ]; then hn_say "error: could not clear an earlier run's stage"; return 0; fi
  hn_src=$(ov_src hotspot-name.apk); bs_src=$(ov_src boot-strings.apk)
  hn_want=glassworks
  if [ "$(getprop $HN_PROP)" = android ] || [ -z "$hn_src" ]; then hn_want=android; hn_src=""; fi
  if [ -z "$hn_src" ] && [ -z "$bs_src" ]; then
    if [ -e "$OV_MOD" ]; then
      if ! rm -rf "$OV_MOD" || [ -e "$OV_MOD" ]; then hn_say "error: could not remove the overlay module"; return 0; fi
      say "overlays: module removed (Android's own names from the next restart)"
    fi
  else
    [ -d "$OV_MODS" ] || { hn_say "error: no Magisk modules dir"; return 0; }
    t_=$OV_STAGE
    if ! { mkdir -p "$t_" &&
        printf '%s\n' "id=glassworks_xl_overlays" "name=Glassworks overlays" "version=1" "versionCode=1" "author=Glassworks" \
          "description=The setup hotspot's name and the boot screen's words on the Shelly Wall Display XL (installed by the frame agent)" \
          > "$t_/module.prop"; }; then
      rm -rf "$t_"; hn_say "error: could not write the overlay module"; return 0
    fi
    for s_ in $hn_src $bs_src; do
      n_=$(ov_name "${s_##*/}"); p_=$t_/system/product/overlay/$n_
      if ! { mkdir -p "$p_" && cp "$s_" "$p_/$n_.apk"; }; then rm -rf "$t_"; hn_say "error: could not write the overlay module"; return 0; fi
    done
    { [ ! -e "$OV_MOD/disable" ] || : > "$t_/disable"; }   # the operator's off switch in Magisk stays
    chown -R root:root "$t_" 2>/dev/null; find "$t_" -type d -exec chmod 755 {} +; find "$t_" -type f -exec chmod 644 {} +
    chcon -R u:object_r:system_file:s0 "$t_" 2>/dev/null
    if diff -r "$t_" "$OV_MOD" >/dev/null 2>&1; then
      rm -rf "$t_"   # the module already holds exactly these
    elif { [ -e "$OV_MOD" ] && ! rm -rf "$OV_MOD"; } || [ -e "$OV_MOD" ] || ! mv "$t_" "$OV_MOD"; then
      rm -rf "$t_"; hn_say "error: could not put the overlay module in place"; return 0
    else
      say "overlays: module in place (from the next restart)"
    fi
  fi
  # What runs now: Android applies a preinstalled overlay only while its APK is mounted under /product/overlay.
  off_=""; if [ "$hn_want" = glassworks ] && [ -e "$OV_MOD/disable" ]; then hn_want=android; off_=1; fi
  noenv_=""; if [ "$hn_want" = glassworks ] && [ ! -f "$OV_MAGISK_BB" ]; then hn_want=android; noenv_=1; fi
  if ! o_=$(timeout ${GWA_OV_TIMEOUT:-20} cmd overlay list $HN_PKG 2>/dev/null); then
    hn_say "error: Android didn't say whether the overlay is on"; return 0
  fi
  case "$o_" in *"[x] $HN_PKG"*) if [ -f "$OV_LIVE/GlassworksHotspotName/GlassworksHotspotName.apk" ]; then live_=glassworks; else live_=android; fi ;; *) live_=android ;; esac
  if [ "$hn_want" != "$live_" ]; then hn_say "$hn_want after a restart"
  elif [ -n "$off_" ]; then hn_say "android: the module is disabled in Magisk"
  elif [ -n "$noenv_" ]; then hn_say "android: Magisk loads no modules here (no $OV_MAGISK_BB)"
  else hn_say "$hn_want"; fi
}

# --- the Bluetooth adapter's address (bluetooth-address) ---------------------------------------------------------
# Android hides it from apps; the Bluetooth proxy sends it to Home Assistant, as an ESPHome proxy does. Once Android
# knows a real one, it goes to $PUB_DIR/bluetooth-address (root 0644). Tried at most once a minute until then.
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
  # Bounded: this runs before enforce, so a `settings` that never returns must not stall supervision.
  # Its own exit status decides: what a failed or timed-out lookup printed is dropped.
  a_=$(timeout ${GWA_BT_TIMEOUT:-10} settings get secure bluetooth_address 2>/dev/null) || a_=""
  a_=$(printf '%s' "$a_" | tr -d '\r')
  bt_valid "$a_" || return 0
  a_=$(echo "$a_" | tr a-f A-F)
  if [ -L "$PUB_DIR" ] || { [ -e "$PUB_DIR" ] && [ ! -d "$PUB_DIR" ]; }; then rm -rf "$PUB_DIR"; fi
  mkdir -p "$PUB_DIR" && chown root:root "$PUB_DIR" && chmod 755 "$PUB_DIR" || return 0
  if [ -L "$PUB_DIR/bluetooth-address" ] || [ "$(cat "$PUB_DIR/bluetooth-address" 2>/dev/null)" != "$a_" ]; then
    rm -f "$PUB_DIR/.bluetooth-address.tmp" "$PUB_DIR/bluetooth-address"
    { echo "$a_" > "$PUB_DIR/.bluetooth-address.tmp" && chmod 644 "$PUB_DIR/.bluetooth-address.tmp" &&
      mv -f "$PUB_DIR/.bluetooth-address.tmp" "$PUB_DIR/bluetooth-address"; } || return 0
  fi
  BT_DONE=1; say "bluetooth address published for the app"
}

# --- files the app hands over --------------------------------------------------------------------
# take_app_file <path relative to files/> <N|max:N> <dest> [move]: copies a file the kiosk wrote into a
# root-only place. Uses glassworks_verify when present; otherwise checks every path component is not a
# symlink and is owned by APP_UID, regular, 1 link, and within the size limit. Returns 1 when absent,
# 2 with WHY when refused; sets TAKE_MTIME.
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

# --- USB ADB hardening & allowed computers (Manage's Security page) ------------------------------
# Stock Blake firmware ships with ro.adb.secure=0 (no key check) and init.rc sets service.adb.tcp.port=5555
# (unauthenticated ADB over Wi-Fi). glassworks.rc closes TCP 5555 on boot and glassworks_loader.sh enforces
# ro.adb.secure=1 via Magisk's resetprop before adbd starts; this section enforces both as a belt-and-suspenders
# check and manages /data/misc/adb/adb_keys for Manage's Security page (same contract as S1).
ADB_KEYS=${GWA_ADB_KEYS:-/data/misc/adb/adb_keys}
ADB_STATUS=sys.glassworks.adb.status
ADB_AUTH=sys.glassworks.adb.auth
ADB_AUTH_PROP=persist.glassworks.adb_auth
APP_ADB_REQ=adb/request
ADB_ASK=$DIR/adb-asking
ADB_REVOKED=$DIR/adb-revoked
ADB_ONCE=$DIR/adb-once
ADB_TTL=${GWA_ADB_TTL:-600}
ADB_PID=""; ADB_LISTED=""; ADB_WHY=""; ADB_AUTH_SHOWN=""
adb_say() { [ "$1" = "$(getprop $ADB_STATUS)" ] && return 0; setp $ADB_STATUS "$1"; say "adb: $1"; }
adb_auth_say() { [ "$1" = "$ADB_AUTH_SHOWN" ] && return 0; ADB_AUTH_SHOWN=$1; setp $ADB_AUTH "$1"; say "adb auth: $1"; }
adb_resetprop() {
  if [ -n "$GWA_RESETPROP" ]; then "$GWA_RESETPROP" "$@"
  elif [ -x "$BOOT/resetprop" ]; then "$BOOT/resetprop" "$@"
  elif [ -x "$BOOT/magisk" ]; then "$BOOT/magisk" resetprop "$@"
  elif command -v resetprop >/dev/null 2>&1; then resetprop "$@"
  else return 1; fi
}
adb_harden() { # closes TCP ADB and enforces ro.adb.secure=1 unless persist.glassworks.adb_auth=off
  restart_=""
  tp_=$(getprop service.adb.tcp.port)
  case "$tp_" in ''|-1|0) ;; *) setprop service.adb.tcp.port -1; restart_=1; say "adb: closed network port $tp_" ;; esac
  want_=$(getprop $ADB_AUTH_PROP); [ "$want_" = off ] || want_=on
  live_=$(getprop ro.adb.secure)
  if [ "$want_" = on ] && [ "$live_" != 1 ]; then
    if adb_resetprop ro.adb.secure 1 2>/dev/null; then
      live_=$(getprop ro.adb.secure); restart_=1
    fi
  fi
  [ -n "$restart_" ] && setprop ctl.restart adbd
  if [ "$want_" = off ]; then
    if [ "$live_" = 1 ]; then adb_auth_say "off after a restart"; else adb_auth_say off; fi
  else
    if [ "$live_" = 1 ]; then adb_auth_say on; else adb_auth_say "on after a restart"; fi
  fi
}
adb_fp() { # key line -> its fingerprint (AA:BB:..., 16 pairs), or 1 when it isn't a key adb makes (524 bytes)
  b_=${1%% *}
  case "$b_" in ''|*[!A-Za-z0-9+/=]*) return 1 ;; esac
  [ ${#b_} = 700 ] || return 1
  [ $(( $(printf '%s' "$b_" | base64 -d 2>/dev/null | wc -c) + 0 )) -eq 524 ] || return 1
  h_=$(printf '%s' "$b_" | base64 -d 2>/dev/null | md5sum) || return 1
  h_=${h_%% *}; [ ${#h_} = 32 ] || return 1
  printf '%s\n' "$h_" | tr a-f A-F | sed 's/../&:/g; s/:$//'
}
adb_line_ok() { # a key line as adb writes it: the key, then an optional printable name of up to 64 bytes
  case "$1" in *[!\ -~]*) return 1 ;; esac
  ln_=${1#* }; [ "$ln_" = "$1" ] && return 0
  [ ${#ln_} -le 64 ]
}
adb_has() { # fingerprint -> 0 when a key with it is in $ADB_KEYS
  [ -n "$1" ] || return 1
  [ -f "$ADB_KEYS" ] || return 1
  while IFS= read -r hk_ || [ -n "$hk_" ]; do [ "$(adb_fp "$hk_")" = "$1" ] && return 0; done < "$ADB_KEYS"
  return 1
}
adb_put() { # name: stdin to $PUB_DIR/<name>, root 0644, atomically
  if [ -L "$PUB_DIR" ] || { [ -e "$PUB_DIR" ] && [ ! -d "$PUB_DIR" ]; }; then rm -rf "$PUB_DIR"; fi
  { mkdir -p "$PUB_DIR" && chown root:root "$PUB_DIR" && chmod 755 "$PUB_DIR"; } || { cat > /dev/null; return 1; }
  rm -f "$PUB_DIR/.$1.tmp"
  cat > "$PUB_DIR/.$1.tmp" && chmod 644 "$PUB_DIR/.$1.tmp" && mv -f "$PUB_DIR/.$1.tmp" "$PUB_DIR/$1"
}
adb_installer() { # fingerprint -> 0 when it is the boot image's key
  [ -n "$1" ] || return 1
  [ -s "$BOOT/glassworks_adb_keys" ] || return 1
  while IFS= read -r ik_ || [ -n "$ik_" ]; do [ "$(adb_fp "$ik_")" = "$1" ] && return 0; done < "$BOOT/glassworks_adb_keys"
  return 1
}
adb_list() { # publishes $PUB_DIR/adb-keys when $ADB_KEYS changed (or [force])
  s_=$(stat -c %Y:%s:%i "$ADB_KEYS" 2>/dev/null)
  [ -z "$1" ] && [ "$s_" = "$ADB_LISTED" ] && [ -f "$PUB_DIR/adb-keys" ] && return 0
  { [ -f "$ADB_KEYS" ] && sn_=" " && while IFS= read -r lk_ || [ -n "$lk_" ]; do
      adb_line_ok "$lk_" || continue
      f_=$(adb_fp "$lk_") || continue
      case "$sn_" in *" $f_ "*) continue ;; esac; sn_="$sn_$f_ "
      if adb_installer "$f_"; then echo "installer $f_ $lk_"; else echo "added $f_ $lk_"; fi
    done < "$ADB_KEYS"; } | adb_put adb-keys && ADB_LISTED=$s_
  read -r a_ af_ rest_ < "$ADB_ASK" 2>/dev/null && adb_has "$af_" && { rm -f "$ADB_ASK"; : | adb_put adb-asking; }
  return 0
}
adb_write() { # file: replaces $ADB_KEYS with it, keeping owner, mode and label
  own_=$(stat -c %u:%g "$ADB_KEYS" 2>/dev/null); mode_=$(stat -c %a "$ADB_KEYS" 2>/dev/null)
  chown "${own_:-1000:2000}" "$1" && chmod "${mode_:-640}" "$1" && mv -f "$1" "$ADB_KEYS" || { rm -f "$1"; return 1; }
  restorecon "$ADB_KEYS" 2>/dev/null; return 0
}
adb_build() { # fingerprint-to-leave-out|"" extra-lines|"": $ADB_KEYS.gw.tmp
  n_=0; b_=0
  mkdir -p "${ADB_KEYS%/*}" || return 1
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
adb_revoked() { [ -n "$1" ] && grep -qxF "$1" "$ADB_REVOKED" 2>/dev/null; }
adb_revoke() { # fingerprint add|drop
  { grep -vxF "$1" "$ADB_REVOKED" 2>/dev/null; [ "$2" != add ] || echo "$1"; } > "$ADB_REVOKED.tmp" &&
    if [ "$2" = add ]; then grep -qxF "$1" "$ADB_REVOKED.tmp"; else ! grep -qxF "$1" "$ADB_REVOKED.tmp"; fi &&
    chmod 600 "$ADB_REVOKED.tmp" && mv -f "$ADB_REVOKED.tmp" "$ADB_REVOKED" || { rm -f "$ADB_REVOKED.tmp"; return 1; }
}
adb_restore() { # once per start: boot image keys missing from $ADB_KEYS go back, unless removed on Manage
  [ -s "$BOOT/glassworks_adb_keys" ] || return 0
  rs_=""
  while IFS= read -r bk_ || [ -n "$bk_" ]; do
    adb_line_ok "$bk_" || continue
    bf_=$(adb_fp "$bk_") || continue
    adb_has "$bf_" || adb_revoked "$bf_" || rs_="$rs_$bk_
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
      read -r a_ af_ rest_ < "$ADB_ASK" 2>/dev/null && [ "$af_" = "$f_" ] && { rm -f "$ADB_ASK"; : | adb_put adb-asking; }
      return 0 ;;
  esac
  nk_=$(printf '%s' "${1#*Received public key: }" | tr -d '\r')
  adb_line_ok "$nk_" || return 0
  f_=$(adb_fp "$nk_") || return 0
  [ $(( $(date +%s) - t_ )) -le "$ADB_TTL" ] || return 0
  adb_has "$f_" && return 0
  while read -r ot_ of_; do
    [ "$of_" = "$f_" ] || continue
    case "$ot_" in [0-9]*.[0-9][0-9][0-9]) ;; *) continue ;; esac
    { [ "$t_" -lt "${ot_%.*}" ] || { [ "$t_" = "${ot_%.*}" ] && [ "1$ms_" -le "1${ot_#*.}" ]; }; } 2>/dev/null && return 0
  done < "$ADB_ONCE" 2>/dev/null
  ( umask 077; printf '%s %s %s\n' "$t_.$ms_" "$f_" "$nk_" > "$ADB_ASK.tmp" ) && mv -f "$ADB_ASK.tmp" "$ADB_ASK" || return 0
  printf '%s %s %s\n' "$t_" "$f_" "$nk_" | adb_put adb-asking
  say "adb: a computer is asking to connect over USB"
}
adb_timeout() { # turn off Android's 7-day adb authorization timeout
  v_=$(timeout ${GWA_ADB_SETTINGS_TIMEOUT:-10} settings get global adb_allowed_connection_time 2>/dev/null | tr -d '\r') || return 1
  [ "$v_" = 0 ] && return 0
  timeout ${GWA_ADB_SETTINGS_TIMEOUT:-10} settings put global adb_allowed_connection_time 0 >/dev/null 2>&1 || return 1
  [ "$(timeout ${GWA_ADB_SETTINGS_TIMEOUT:-10} settings get global adb_allowed_connection_time 2>/dev/null | tr -d '\r')" = 0 ] || return 1
  say "adb: Android's 7-day adb key timeout turned off (was ${v_:-unset})"
}
adb_start() { # background follower: disables 7-day timeout, watches AdbDebuggingManager log lines
  adb_say starting
  parent_=$$
  ( adb_nap() { n_=$1; while [ $n_ -gt 0 ]; do kill -0 "$parent_" 2>/dev/null || exit 0; sleep 1; n_=$((n_ - 1)); done; }
    i_=0
    until adb_timeout; do
      i_=$((i_ + 1)); [ $i_ -ge ${GWA_ADB_TRIES:-20} ] && { adb_say "error Android's adb key timeout couldn't be turned off"; break; }
      adb_nap ${GWA_ADB_RETRY:-30}
    done
    [ $i_ -lt ${GWA_ADB_TRIES:-20} ] && adb_say ok
    from_=time
    while kill -0 "$parent_" 2>/dev/null; do
      fs_=$(date +%s)
      if [ $from_ = time ]; then ft_="$((fs_ - ADB_TTL)).000"; else ft_=1; fi
      logcat -b system -v epoch -T "$ft_" -s AdbDebuggingManager:D 2>/dev/null |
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
  read -r id_ op_ fp_ rest_ < "$DIR/adb-request"; rm -f "$DIR/adb-request"
  case "$id_" in ''|*[!0-9a-z]*) say "adb: request refused: bad id"; return 0 ;; esac
  [ ${#id_} -le 32 ] || { say "adb: request refused: bad id"; return 0; }
  age_=$(( $(date +%s) - TAKE_MTIME ))
  [ $age_ -le 120 ] || { adb_answer "$id_" error "too old (${age_} s), ignored"; return 0; }
  case "$fp_" in [0-9A-F][0-9A-F]:*) ;; *) adb_answer "$id_" error "not a fingerprint"; return 0 ;; esac
  [ ${#fp_} = 47 ] && [ -z "$(printf '%s' "$fp_" | tr -d '0-9A-F:')" ] || { adb_answer "$id_" error "not a fingerprint"; return 0; }
  case "$op_" in
    allow) adb_allow "$id_" "$fp_" ;;
    once) adb_allow "$id_" "$fp_" once ;;
    remove) adb_remove "$id_" "$fp_" ;;
    *) adb_answer "$id_" error "unknown request" ;;
  esac
  adb_list force
}
ADB_DIALOG=com.android.systemui/com.android.systemui.usb.UsbDebuggingActivity
ADB_DLG=$DIR/adb-dialog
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
adb_allow() { # id fingerprint [once] (IAdbManager.TRANSACTION_allowDebugging = 1 on Android 11 Blake)
  if ! read -r atm_ af_ ak_ < "$ADB_ASK" 2>/dev/null; then adb_answer "$1" error "none-asking"; return 0; fi
  case "$atm_" in [0-9]*.[0-9][0-9][0-9]) ;; *) adb_answer "$1" error "none-asking"; return 0 ;; esac
  at_=${atm_%.*}
  case "$at_" in ''|*[!0-9]*) adb_answer "$1" error "none-asking"; return 0 ;; esac
  [ $(( $(date +%s) - at_ )) -le "$ADB_TTL" ] || { adb_answer "$1" error "none-asking"; return 0; }
  [ "$af_" = "$2" ] || { adb_answer "$1" error "changed"; return 0; }
  if adb_has "$2"; then
    adb_revoked "$2" && adb_revoke "$2" drop
    rm -f "$ADB_ASK"; : | adb_put adb-asking; adb_answer "$1" ok "already"; adb_dialog_want "$2"; return 0
  fi
  if [ "$3" = once ]; then
    timeout 10 service call adb 1 i32 0 s16 "$ak_" >/dev/null 2>&1 || { adb_answer "$1" error "Android's allowDebugging call failed"; return 0; }
    now_=$(date +%s)
    ( umask 077; { while read -r ot_ of_; do
        case "$ot_" in [0-9]*.[0-9][0-9][0-9]) ;; *) continue ;; esac
        [ "$of_" != "$2" ] && [ $((now_ - ${ot_%.*})) -le "$ADB_TTL" ] && printf '%s %s\n' "$ot_" "$of_"
      done < "$ADB_ONCE" 2>/dev/null; printf '%s %s\n' "$atm_" "$2"; } > "$ADB_ONCE.tmp" && mv -f "$ADB_ONCE.tmp" "$ADB_ONCE" )
    rm -f "$ADB_ASK"; : | adb_put adb-asking
    adb_answer "$1" ok "once"; adb_dialog_want "$2"; return 0
  fi
  timeout 10 service call adb 1 i32 1 s16 "$ak_" >/dev/null 2>&1 || say "adb: Android's allowDebugging call failed"
  sleep ${GWA_ADB_SETTLE:-2}
  if ! adb_has "$2"; then
    adb_build "" "$ak_" && adb_write "$ADB_KEYS.gw.tmp" ||
      { adb_answer "$1" error "couldn't write the adb key list"; return 0; }
  fi
  if ! adb_has "$2"; then adb_answer "$1" error "the key isn't in the adb key list after writing it"; return 0; fi
  adb_revoked "$2" && { adb_revoke "$2" drop || say "adb: couldn't clear the installer key's removal"; }
  rm -f "$ADB_ASK"; : | adb_put adb-asking
  adb_answer "$1" ok "allowed"; adb_dialog_want "$2"
}
adb_remove() { # id fingerprint
  adb_has "$2" || { adb_answer "$1" error "not-listed"; return 0; }
  if adb_installer "$2"; then adb_revoke "$2" add || { adb_answer "$1" error "couldn't record the removal"; return 0; }; fi
  adb_build "$2" "" && adb_write "$ADB_KEYS.gw.tmp" || { adb_answer "$1" error "couldn't write the adb key list"; return 0; }
  if adb_has "$2"; then adb_answer "$1" error "the key is still in the adb key list"; return 0; fi
  adb_answer "$1" ok "removed"
}

# --- main ------------------------------------------------------------------------------------
loops_stop() { tz_stop; portal_stop; adb_stop; }
tz_start
portal_start
ov_apply
adb_harden
adb_restore
adb_start
[ -n "$GWA_ONCE" ] && LOOPS=$GWA_ONCE   # tests: run this many loops, then exit
while true; do
  adb_harden
  adb_request
  adb_dialog_close
  adb_list
  bt_publish
  if [ -n "$LOOPS" ]; then LOOPS=$((LOOPS - 1)); [ $LOOPS -le 0 ] && { loops_stop; exit 0; }; fi
  sleep ${GWA_SLEEP:-5}
done
