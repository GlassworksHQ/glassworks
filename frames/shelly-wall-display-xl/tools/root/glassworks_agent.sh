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
BOOT=${0%/*}
DIR=${GWA_DIR:-/data/glassworks/agent}     # root 0700: stages and developer copies
PUB_DIR=${GWA_PUB:-/data/glassworks-pub}   # root 0755, app-readable
APP_DATA=${GWA_APP_DATA:-/data/data/dev.glassworks.shelly_xl}
RBUNDLE=${GW_BUNDLE:-}
SOURCE=${GW_SOURCE:-boot}
DEV=${GW_DEV:-}
APP_UID=""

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

# --- main ------------------------------------------------------------------------------------
loops_stop() { tz_stop; portal_stop; }
tz_start
portal_start
ov_apply
[ -n "$GWA_ONCE" ] && LOOPS=$GWA_ONCE   # tests: run this many loops, then exit
while true; do
  bt_publish
  if [ -n "$LOOPS" ]; then LOOPS=$((LOOPS - 1)); [ $LOOPS -le 0 ] && { loops_stop; exit 0; }; fi
  sleep ${GWA_SLEEP:-5}
done
