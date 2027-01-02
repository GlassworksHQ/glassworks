#!/usr/bin/env bash
# Shared off-device tests for frame-agent/ under a POSIX/mksh shell.
set -uo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
FA_DIR="$(cd "$HERE/.." && pwd)"
SH=${SH:-sh}
PASS=0; FAIL=0

ok() { PASS=$((PASS + 1)); echo "ok   $*"; }
no() { FAIL=$((FAIL + 1)); echo "FAIL $*"; }
eq() { if [ "$2" = "$3" ]; then ok "$1"; else no "$1: expected '$3', got '$2'"; fi; }
has() { case "$2" in *"$3"*) ok "$1" ;; *) no "$1: '$2' lacks '$3'" ;; esac; }

prop() { cat "$T/props/$1" 2>/dev/null || true; }
setp() { printf '%s' "$2" > "$T/props/$1"; }
mock() { printf '#!/bin/sh\n%s\n' "$2" > "$T/bin/$1"; chmod +x "$T/bin/$1"; }

fresh() {
  T=$(mktemp -d); export T
  mkdir -p "$T/bin" "$T/props" "$T/pm" "$T/mods" "$T/bundle" "$T/pub" "$T/agent" "$T/boot" "$T/net" "$T/run"
  mock getprop 'cat "$T/props/$1" 2>/dev/null; exit 0'
  mock setprop 'printf "%s" "$2" > "$T/props/$1"; printf "%s=%s\n" "$1" "$2" >> "$T/setprop.log"'
  mock log ':'
  mock chown ':'
  mock chcon ':'
  mock restorecon ':'
  mock am ':'
  mock mount 'echo "$*" >> "$T/mounts"'
  mock svc 'echo "$*" >> "$T/svc.log"'
  mock timeout 'shift; exec "$@"'
  mock pidof 'case "$1" in system_server) echo 100 ;; hostapd) [ -f "$T/hostapd" ] && echo 200 || exit 1 ;; *) exit 1 ;; esac'
  mock ip 'cat "$T/ip.out" 2>/dev/null; exit 0'
  mock iptables 'echo "v4 $*" >> "$T/ipt.log"'
  mock ip6tables 'echo "v6 $*" >> "$T/ipt.log"'
  mock iptables-save 'cat "$T/ipt4.nat" 2>/dev/null || printf "*nat\n:PREROUTING ACCEPT [0:0]\nCOMMIT\n"'
  mock ip6tables-save 'if [ -f "$T/no-ip6-nat" ]; then exit 1; fi; cat "$T/ipt6.nat" 2>/dev/null || printf "*nat\n:PREROUTING ACCEPT [0:0]\nCOMMIT\n"'
  mock iptables-restore 'cat > "$T/ipt4.last"'
  mock ip6tables-restore 'if [ -f "$T/no-ip6-nat" ]; then exit 1; fi; cat > "$T/ipt6.last"'
  mock resetprop 'printf "%s" "$2" > "$T/props/$1"; printf "%s=%s\n" "$1" "$2" >> "$T/resetprop.log"'
  mock cmd 'cat "$T/overlay-list" 2>/dev/null; exit 0'
  mock logcat 'cat "$T/logcat" 2>/dev/null; sleep 1'
  mock dumpsys 'exit 0'
  mock pkill ':'
  mock settings 'printf "%s\n" "$*" >> "$T/settings.log"; case "$1 $2 $3" in
    "get secure bluetooth_address") cat "$T/bt" 2>/dev/null ;;
    "get global auto_time_zone") echo 0 ;;
    "get global wifi_on") cat "$T/wifi_on" 2>/dev/null || echo 0 ;;
    "get global adb_allowed_connection_time") cat "$T/adb-timeout" 2>/dev/null || echo 604800000 ;;
    "put global adb_allowed_connection_time") printf "%s" "$4" > "$T/adb-timeout" ;;
    put*) : ;;
  esac'
  mock service 'case "$2" in
    alarm) z=$5; [ "$z" = Bad/Zone ] || printf "%s" "$z" > "$T/props/persist.sys.timezone" ;;
    adb) printf "%s %s %s\n" "$3" "$5" "$7" >> "$T/adb-calls" ;;
  esac'
  # stat -c supporting both root (0) for $T/root-owned/* and app uid (10999) for everything else
  mock stat 'f=$2; p=$3; python3 -c "import os,sys
p=sys.argv[2]; s=os.lstat(p)
u=0 if p.startswith(os.environ[\"T\"]+\"/root-owned\") else (10999 if s.st_uid==os.getuid() else s.st_uid)
m={\"%u\":u,\"%s\":s.st_size,\"%h\":s.st_nlink,\"%Y\":int(s.st_mtime),\"%Y:%s:%i\":f\"{int(s.st_mtime)}:{s.st_size}:{s.st_ino}\",\"%u:%g\":f\"{u}:{s.st_gid}\",\"%a\":oct(s.st_mode&0o777)[2:]}
print(m[sys.argv[1]])" "$f" "$p"'
  mock pm 'case "$1" in
    path) [ -f "$T/pm/$2" ] && echo "package:/data/app/$2/base.apk" || exit 1 ;;
    list) want=""; for a in "$@"; do case "$a" in list|packages|-U|--show-versioncode) ;; *) want=$a ;; esac; done
          for f in "$T/pm"/*; do [ -f "$f" ] || continue; n=${f##*/}
            case "$n" in *"$want"*) echo "package:$n versionCode:$(cat "$f") uid:$(cat "$T/pm-uid.$n" 2>/dev/null || echo 10999)" ;; esac; done ;;
    install) cat > "$T/installed.apk"; if [ -f "$T/pm-fail" ]; then echo "Failure [INSTALL_FAILED_UPDATE_INCOMPATIBLE]"; exit 1; fi
             v=$(cat "$T/pm/com.example.panel"); echo $((v + ${PM_BUMP:-1})) > "$T/pm/com.example.panel"
             [ -f "$T/pm-sneak" ] && echo 1 > "$T/pm/com.example.sneak"; echo Success ;;
    uninstall) rm -f "$T/pm/$2"; echo Success ;;
  esac'
  export PATH="$T/bin:$PATH"
}

write_frame_conf() {
  cat > "$T/boot/glassworks_frame.sh" <<EOF
FRAME_ID=test-frame
BOOT_FRAME_VERSION=0.2.0
PKG=com.example.panel
ACTIVITY=\$PKG/.MainActivity
ANIM_DEFAULT=$T/stock-anim.zip
LONG_SLOTS="agent extra"
ONESHOT_SLOTS="firstboot update"
LOADER_ADB_SECURE=${1:-0}
FIRSTBOOT_OLD_MARK=${2:-}
FIRSTBOOT_REAUTH_ADB=${3:-0}
FIRSTBOOT_USB_BOUNCE=${4:-0}
FIRSTBOOT_REPLACE_MTP=${5:-0}
EOF
}

echo "# shell: $SH"

# --- 1. glassworks_loader.sh ---------------------------------------------------------------------
fresh
cp "$FA_DIR/glassworks_loader.sh" "$T/boot/"
GW_KMSG="$T/kmsg" "$SH" "$T/boot/glassworks_loader.sh" boot >/dev/null 2>&1
eq "loader: exits 2 without glassworks_frame.sh" "$?" 2

write_frame_conf 1
printf 'stock' > "$T/stock-anim.zip"
printf 'boot-anim' > "$T/boot/glassworks_bootanimation.zip"
printf 'QAAAAtestkey1 installer@host\n' > "$T/boot/glassworks_adb_keys"
GW_ROOT="$T/root-owned/gw" GW_RUN="$T/root-owned/run" GW_PUB="$T/root-owned/pub" \
  GW_ADB_KEYS="$T/adb/adb_keys" GW_KMSG="$T/kmsg" \
  "$SH" "$T/boot/glassworks_loader.sh" boot >/dev/null 2>&1
eq "loader boot: sets ro.glassworks.frame.id" "$(prop ro.glassworks.frame.id)" test-frame
eq "loader boot: sets ro.glassworks.frame.version" "$(prop ro.glassworks.frame.version)" 0.2.0
eq "loader boot: publishes frame-bundle state" "$(cat "$T/root-owned/pub/frame-bundle")" "none - 0 -"
has "loader boot: mounts boot animation over ANIM_DEFAULT" "$(cat "$T/mounts")" "$T/boot/glassworks_bootanimation.zip $T/stock-anim.zip"
eq "loader boot: LOADER_ADB_SECURE=1 seeds installer key" "$(cat "$T/adb/adb_keys")" "QAAAAtestkey1 installer@host"
eq "loader boot: LOADER_ADB_SECURE=1 enforces ro.adb.secure=1" "$(prop ro.adb.secure)" 1

# LOADER_ADB_SECURE respects persist.glassworks.adb_auth=off
rm -f "$T/props/ro.adb.secure" "$T/adb/adb_keys"
setp persist.glassworks.adb_auth off
GW_ROOT="$T/root-owned/gw" GW_RUN="$T/root-owned/run" GW_PUB="$T/root-owned/pub" \
  GW_ADB_KEYS="$T/adb/adb_keys" GW_KMSG="$T/kmsg" \
  "$SH" "$T/boot/glassworks_loader.sh" boot >/dev/null 2>&1
eq "loader boot: adb_auth=off skips resetprop" "$(prop ro.adb.secure)" ""

# optional frame_boot() hook runs at post-fs-data
printf 'frame_boot() { setprop test.frame_boot ran; }\n' >> "$T/boot/glassworks_frame.sh"
GW_ROOT="$T/root-owned/gw" GW_RUN="$T/root-owned/run" GW_PUB="$T/root-owned/pub" \
  GW_ADB_KEYS="$T/adb/adb_keys" GW_KMSG="$T/kmsg" \
  "$SH" "$T/boot/glassworks_loader.sh" boot >/dev/null 2>&1
eq "loader boot: runs frame_boot hook" "$(prop test.frame_boot)" ran

# slot validation
printf '#!/bin/sh\nsetprop test.slot "${GW_SOURCE}|${GW_BOOT}"\n' > "$T/boot/glassworks_extra.sh"
GW_SH="$SH" GW_ROOT="$T/root-owned/gw" GW_RUN="$T/root-owned/run" GW_KMSG="$T/kmsg" \
  "$SH" "$T/boot/glassworks_loader.sh" run extra >/dev/null 2>&1
eq "loader run: dispatches custom LONG_SLOTS entry" "$(prop test.slot)" "boot|$T/boot"
GW_SH="$SH" GW_ROOT="$T/root-owned/gw" GW_RUN="$T/root-owned/run" GW_KMSG="$T/kmsg" \
  "$SH" "$T/boot/glassworks_loader.sh" run bogus >/dev/null 2>&1
eq "loader run: rejects unknown slot" "$?" 2
rm -rf "$T"

# 1b. the ADB key folder is repaired on every frame, including one whose installer key was removed (adb-revoked)
fresh
cp "$FA_DIR/glassworks_loader.sh" "$T/boot/"
write_frame_conf 0
printf 'stock' > "$T/stock-anim.zip"
mock chown 'printf "%s\n" "$*" >> "$T/chown.log"'
mock chmod 'printf "%s\n" "$*" >> "$T/chmod.log"'
mock restorecon 'printf "%s\n" "$*" >> "$T/restorecon.log"'
mkdir -p "$T/root-owned/gw/agent"; : > "$T/root-owned/gw/agent/adb-revoked"
printf 'QAAAAtestkey1 installer@host\n' > "$T/boot/glassworks_adb_keys"
GW_ROOT="$T/root-owned/gw" GW_RUN="$T/root-owned/run" GW_PUB="$T/root-owned/pub" \
  GW_ADB_KEYS="$T/adb/adb_keys" GW_KMSG="$T/kmsg" \
  "$SH" "$T/boot/glassworks_loader.sh" boot >/dev/null 2>&1
has "loader revoked: repairs key folder owner" "$(grep -x "system:shell $T/adb" "$T/chown.log" 2>/dev/null)" "system:shell $T/adb"
has "loader revoked: repairs key folder mode 2750" "$(grep -x "2750 $T/adb" "$T/chmod.log" 2>/dev/null)" "2750 $T/adb"
has "loader revoked: relabels key folder" "$(grep -x "$T/adb" "$T/restorecon.log" 2>/dev/null)" "$T/adb"
eq "loader revoked: leaves the excluded key out" "$(cat "$T/adb/adb_keys" 2>/dev/null)" ""
rm -rf "$T"

# 1c. (LOADER_ADB_SECURE=1, revoked marker present: seeding is skipped, the repair still runs) the ADB key folder is repaired on every frame, including one whose installer key was removed (adb-revoked)
fresh
cp "$FA_DIR/glassworks_loader.sh" "$T/boot/"
write_frame_conf 1
printf 'stock' > "$T/stock-anim.zip"
mock chown 'printf "%s\n" "$*" >> "$T/chown.log"'
mock chmod 'printf "%s\n" "$*" >> "$T/chmod.log"'
mock restorecon 'printf "%s\n" "$*" >> "$T/restorecon.log"'
mkdir -p "$T/root-owned/gw/agent"; : > "$T/root-owned/gw/agent/adb-revoked"
printf 'QAAAAtestkey1 installer@host\n' > "$T/boot/glassworks_adb_keys"
GW_ROOT="$T/root-owned/gw" GW_RUN="$T/root-owned/run" GW_PUB="$T/root-owned/pub" \
  GW_ADB_KEYS="$T/adb/adb_keys" GW_KMSG="$T/kmsg" \
  "$SH" "$T/boot/glassworks_loader.sh" boot >/dev/null 2>&1
has "loader revoked: repairs key folder owner" "$(grep -x "system:shell $T/adb" "$T/chown.log" 2>/dev/null)" "system:shell $T/adb"
has "loader revoked: repairs key folder mode 2750" "$(grep -x "2750 $T/adb" "$T/chmod.log" 2>/dev/null)" "2750 $T/adb"
has "loader revoked: relabels key folder" "$(grep -x "$T/adb" "$T/restorecon.log" 2>/dev/null)" "$T/adb"
eq "loader revoked: leaves the excluded key out" "$(cat "$T/adb/adb_keys" 2>/dev/null)" ""
rm -rf "$T"

# --- 2. glassworks_update.sh ---------------------------------------------------------------------
fresh
write_frame_conf
# The compile after an update is off here: its own cases are the S1's (frames/aqara-s1-plus/tools/radio/test).
setp persist.glassworks.compile_after_update off
mkdir -p "$T/data/files/update" "$T/stage"
echo 100 > "$T/pm/com.example.panel"; echo 10999 > "$T/pm-uid.com.example.panel"
printf 'apk-payload' > "$T/data/files/update/pending.apk"

GWU_DATA="$T/data" GWU_STAGE="$T/stage/update" GWU_RESTART_WAIT=0 GW_BOOT="$T/boot" \
  "$SH" "$FA_DIR/glassworks_update.sh" >/dev/null 2>&1
eq "update: installs using boot glassworks_frame.sh" "$?" 0
eq "update: status reports updated versionCode" "$(prop sys.glassworks.update.status)" "ok: com.example.panel 100 -> 101"

# A newer update that stopped the last one's compile and is refused itself (#1201): no compile follows, so its status says so.
upd_refused() { rm -f "$T/data/files/update/pending.apk"; ln -s /etc/hosts "$T/data/files/update/pending.apk"; setp sys.glassworks.compile.status "$1"
  GWU_DATA="$T/data" GWU_STAGE="$T/stage/update" GWU_RESTART_WAIT=0 GW_BOOT="$T/boot" "$SH" "$FA_DIR/glassworks_update.sh" >/dev/null 2>&1
  prop sys.glassworks.compile.status; }
eq "update refused after it stopped a compile: the compile's status says so" "$(upd_refused "skipped: a newer update was requested")" "skipped: the newer update was refused"
has "update refused after it stopped a compile: the update's own status is the error" "$(prop sys.glassworks.update.status)" "error: files/update/pending.apk is a symlink"
eq "update refused otherwise: a finished compile's result stays" "$(upd_refused "ok: speed-profile, versionCode 101, 70 s")" "ok: speed-profile, versionCode 101, 70 s"
rm -f "$T/data/files/update/pending.apk"; printf 'apk-payload' > "$T/data/files/update/pending.apk"

# Works from signed bundle's services/frame.sh even when boot dir lacks glassworks_frame.sh (existing boot images)
mkdir -p "$T/signed-bundle/services"
cp "$T/boot/glassworks_frame.sh" "$T/signed-bundle/services/frame.sh"
GWU_DATA="$T/data" GWU_STAGE="$T/stage/update" GWU_RESTART_WAIT=0 GW_BOOT="$T/empty-boot" GW_BUNDLE="$T/signed-bundle" \
  "$SH" "$FA_DIR/glassworks_update.sh" >/dev/null 2>&1
eq "update: reads services/frame.sh from signed bundle" "$?" 0
eq "update: versionCode bumped via bundle config" "$(prop sys.glassworks.update.status)" "ok: com.example.panel 101 -> 102"

# Refuses when no frame config exists
GWU_DATA="$T/data" GWU_STAGE="$T/stage/update" GWU_RESTART_WAIT=0 GW_BOOT="$T/empty-boot" \
  "$SH" "$FA_DIR/glassworks_update.sh" >/dev/null 2>&1
eq "update: fails closed without frame config" "$?" 1
eq "update: reports missing frame config" "$(prop sys.glassworks.update.status)" "error: missing frame config"

# GW_DEV=1 prefers sibling glassworks_frame.sh over bundle and boot configs
mkdir -p "$T/dev-dir"
cp "$FA_DIR/glassworks_update.sh" "$T/dev-dir/update.sh"
cat > "$T/dev-dir/glassworks_frame.sh" <<'EOF'
PKG=com.example.devpanel
ACTIVITY=$PKG/.MainActivity
EOF
GWU_DATA="$T/data" GWU_STAGE="$T/stage/update" GWU_RESTART_WAIT=0 GW_DEV=1 GW_BOOT="$T/boot" GW_BUNDLE="$T/signed-bundle" \
  "$SH" "$T/dev-dir/update.sh" >/dev/null 2>&1
eq "update (GW_DEV=1): prefers sibling glassworks_frame.sh over bundle/boot" "$(prop sys.glassworks.update.status)" "error: com.example.devpanel is not installed"
rm -rf "$T"

# --- 2b. glassworks_update.sh: the profile the compile after an update reads ----------------------
# profman writes the reference profile from the APK's baseline profile on API 29-30 (Android 10, 11), where one
# of its two APEX paths is executable; anywhere else, or when it fails, ProfileInstaller's broadcast does, as
# before. The rest of the compile (waits, newer updates, dex2oat's priority) has its cases in the S1's
# frames/aqara-s1-plus/tools/radio/test. Fakes: getprop (ro.build.version.sdk), unzip, profman, am, cmd.
fresh
write_frame_conf
mkdir -p "$T/data/files/update" "$T/stage" "$T/apex/art" "$T/apex/runtime"
echo 100 > "$T/pm/com.example.panel"; echo 10999 > "$T/pm-uid.com.example.panel"
printf 'apk-payload' > "$T/data/files/update/pending.apk"
printf 'MemAvailable:     900000 kB\n' > "$T/meminfo"
mock log 'shift 2; printf "%s\n" "$*" >> "$T/log"'
# ProfileInstaller's receiver writes the current profile (unless $T/pi-writes-nothing) and answers result=1.
mock am 'echo "$*" >> "$T/am.log"; case "$1" in broadcast)
  [ ! -f "$T/broadcast-hangs" ] || exec sleep 9
  [ -f "$T/pi-writes-nothing" ] || printf "pi-profile" > "$T/profiles/cur/0/com.example.panel/primary.prof"
  echo "Broadcast completed: result=1" ;; esac'
mock cmd 'case "$1 $2" in "package compile") echo "$*" >> "$T/cmd.log"; echo Success ;; *) exit 0 ;; esac'
# unzip -p <apk> assets/dexopt/baseline.prof: the baseline profile on stdout (none with $T/no-baseline).
mock unzip 'echo "$*" >> "$T/unzip.log"; [ "$1 $3" = "-p assets/dexopt/baseline.prof" ] || exit 9
  [ -f "$T/no-baseline" ] && exit 11; printf "baseline-profile"'
# profman: logs which binary ran and its arguments, keeps what its --profile-file held, and copies it into the
# --reference-profile-file; exits $T/profman-exit's code (and writes nothing then), or writes nothing on 0
# with $T/profman-writes-nothing.
cat > "$T/profman-fake" <<'PF'
#!/bin/sh
echo "$0 $*" >> "$T/profman.log"
[ ! -f "$T/profman-hangs" ] || exec sleep 9
for a in "$@"; do case "$a" in --profile-file=*) src=${a#*=} ;; --reference-profile-file=*) ref=${a#*=} ;; esac; done
echo "$src" > "$T/profman-src"; cat "$src" > "$T/profman-saw" 2>/dev/null
e=$(cat "$T/profman-exit" 2>/dev/null || echo 0); [ "$e" = 0 ] || exit "$e"
[ -f "$T/profman-writes-nothing" ] || cat "$src" > "$ref"
PF
# Shorten the real profile deadline and skip the post-install HOME delay.
sed 's/^PROFILE_TIMEOUT=60$/PROFILE_TIMEOUT=2/;s/^sleep 3$/:/' "$FA_DIR/glassworks_update.sh" > "$T/update.sh"
pm_bin() { cp "$T/profman-fake" "$T/apex/$1/profman"; chmod +x "$T/apex/$1/profman"; } # <art|runtime>
# One update with the compile on and its waits at 0; $1 the API level ("" for none). Every case starts clean.
prun() {
  rm -rf "$T/profiles" "$T/log" "$T/am.log" "$T/cmd.log" "$T/unzip.log" "$T/profman.log" "$T/profman-src" "$T/profman-saw" "$T/setprop.log"
  mkdir -p "$T/profiles/cur/0/com.example.panel"
  [ -f "$T/no-ref-dir" ] || mkdir -p "$T/profiles/ref/com.example.panel"
  if [ -n "$1" ]; then setp ro.build.version.sdk "$1"; else rm -f "$T/props/ro.build.version.sdk"; fi
  GWU_DATA="$T/data" GWU_STAGE="$T/stage/update" GWU_RESTART_WAIT=0 GW_BOOT="$T/boot" \
    GWU_COMPILE_DELAY=0 GWU_COMPILE_RETRY=0 GWU_COMPILE_TRIES=2 GWU_MEMINFO="$T/meminfo" GWU_CGROUPS="$T/no-cgroups" \
    GWU_PROFILES="$T/profiles" GWU_PROFMAN="$T/apex/art/profman $T/apex/runtime/profman" \
    "$SH" "$T/update.sh" >/dev/null 2>&1
}
cst() { prop sys.glassworks.compile.status; }
APK=/data/app/com.example.panel/base.apk
REF="$T/profiles/ref/com.example.panel/primary.prof"
no_tmp() { eq "$1: the baseline's copy is gone from the staging dir" "$(ls "$T/stage/update" | grep -c baseline)" 0; }
broadcast() { cat "$T/am.log" 2>/dev/null | grep -c '^broadcast -a androidx.profileinstaller.action.INSTALL_PROFILE -n com.example.panel/androidx.profileinstaller.ProfileInstallReceiver$'; }

# Android 10: profman in the runtime APEX.
pm_bin runtime
prun 29
has "profman (API 29): the update went in" "$(prop sys.glassworks.update.status)" "ok: com.example.panel 100 -> 101"
eq "profman (API 29): status ends ok, by profman" "$(cst | sed 's/, [0-9]* s,/, N s,/;s/, [0-9]* s$/, N s/')" "ok: speed-profile, versionCode 101, N s, profman"
eq "profman (API 29): the runtime APEX's profman, copy-and-update, into the reference profile, against the installed APK" \
  "$(cat "$T/profman.log")" "$T/apex/runtime/profman --copy-and-update-profile-key --profile-file=$(cat "$T/profman-src") --reference-profile-file=$REF --apk=$APK --dex-location=$APK"
eq "profman (API 29): its input is the APK's baseline profile" "$(cat "$T/profman-saw")" baseline-profile
has "profman (API 29): ...copied out of the installed APK" "$(cat "$T/unzip.log")" "-p $APK assets/dexopt/baseline.prof"
eq "profman (API 29): ...through a file in the service's own staging dir" "$(dirname "$(cat "$T/profman-src")")" "$T/stage/update"
eq "profman (API 29): the reference profile holds the baseline" "$(cat "$REF")" baseline-profile
eq "profman (API 29): no ProfileInstaller broadcast" "$(broadcast)" 0
eq "profman (API 29): compiled from the reference alone" "$(cat "$T/cmd.log")" "package compile -m speed-profile -f --check-prof false com.example.panel"
has "profman (API 29): running status names profman" "$(grep '^sys.glassworks.compile.status=running' "$T/setprop.log")" "running: speed-profile, versionCode 101, 878 MB available, profman"
has "profman (API 29): logged" "$(cat "$T/log")" "compile: profman ($T/apex/runtime/profman) wrote the reference profile"
has "profman (API 29): the test knobs logged" "$(cat "$T/log")" "profiles $T/profiles, profman $T/apex/art/profman $T/apex/runtime/profman"
no_tmp "profman (API 29)"

# Android 11: profman in the ART APEX, first when both are there.
pm_bin art
prun 30
has "profman (API 30): status ends ok, by profman" "$(cst)" ", profman"
has "profman (API 30): the ART APEX's profman first" "$(cat "$T/profman.log")" "$T/apex/art/profman --copy-and-update-profile-key"
eq "profman (API 30): one profman run" "$(wc -l < "$T/profman.log" | tr -d ' ')" 1
eq "profman (API 30): no ProfileInstaller broadcast" "$(broadcast)" 0
has "profman (API 30): compiled from the reference alone" "$(cat "$T/cmd.log")" "--check-prof false"
no_tmp "profman (API 30)"

# Other API levels: ProfileInstaller, profman never run, nothing unzipped.
for api in 28 31 ""; do
  prun "$api"
  w="API ${api:-unset}"
  has "$w: status ends ok, by ProfileInstaller" "$(cst)" ", ProfileInstaller"
  eq "$w: profman not run, nothing unzipped" "$(cat "$T/profman.log" "$T/unzip.log" 2>/dev/null)" ""
  eq "$w: the ProfileInstaller broadcast, once" "$(broadcast)" 1
  eq "$w: the compile as before (current profile merged)" "$(cat "$T/cmd.log")" "package compile -m speed-profile -f com.example.panel"
  has "$w: running status names ProfileInstaller" "$(grep '^sys.glassworks.compile.status=running' "$T/setprop.log")" "MB available, ProfileInstaller"
  has "$w: logged why" "$(cat "$T/log")" "compile: no profman profile (not on API ${api:-unknown}); ProfileInstaller's broadcast instead"
  has "$w: ProfileInstaller's result logged" "$(cat "$T/log")" "compile: ProfileInstaller result=1"
  no_tmp "$w"
done

# profman fails: the broadcast instead.
echo 2 > "$T/profman-exit"
prun 30
has "profman fails: status ends ok, by ProfileInstaller" "$(cst)" ", ProfileInstaller"
eq "profman fails: it ran once" "$(wc -l < "$T/profman.log" | tr -d ' ')" 1
eq "profman fails: the ProfileInstaller broadcast" "$(broadcast)" 1
eq "profman fails: the compile as before" "$(cat "$T/cmd.log")" "package compile -m speed-profile -f com.example.panel"
has "profman fails: logged with its exit code" "$(cat "$T/log")" "compile: no profman profile (profman exit 2); ProfileInstaller's broadcast instead"
no_tmp "profman fails"
rm -f "$T/profman-exit"

# profman hangs: timeout stops it, the broadcast instead.
touch "$T/profman-hangs"
prun 30
has "profman hangs: status ends ok, by ProfileInstaller" "$(cst)" ", ProfileInstaller"
eq "profman hangs: the ProfileInstaller broadcast" "$(broadcast)" 1
has "profman hangs: logged" "$(cat "$T/log")" "compile: no profman profile (profman timed out after 2 s); ProfileInstaller's broadcast instead"
no_tmp "profman hangs"
rm -f "$T/profman-hangs"
touch "$T/broadcast-hangs"
started=$SECONDS
prun 31
if (( SECONDS - started < 7 )); then ok "broadcast has its own deadline"; else no "broadcast held the updater"; fi
eq "hung broadcast with no profile skips cmd" "$(cst)" "skipped: no profile (ProfileInstaller result=none)"
rm "$T/broadcast-hangs"

# A copy an earlier run left (the service stopped mid-step) is removed by the next one.
printf stale > "$T/stage/update/baseline-1.prof"
prun 29
has "stale baseline copy: status ends ok, by profman" "$(cst)" ", profman"
no_tmp "stale baseline copy"

# profman says 0 but leaves no reference profile: the broadcast instead.
touch "$T/profman-writes-nothing"
prun 29
has "profman writes nothing: status ends ok, by ProfileInstaller" "$(cst)" ", ProfileInstaller"
has "profman writes nothing: logged" "$(cat "$T/log")" "(profman left no reference profile)"
no_tmp "profman writes nothing"
rm -f "$T/profman-writes-nothing"

# No baseline profile in the APK: profman not run, the broadcast instead.
touch "$T/no-baseline"
prun 29
has "no baseline in the APK: status ends ok, by ProfileInstaller" "$(cst)" ", ProfileInstaller"
eq "no baseline in the APK: profman not run" "$(cat "$T/profman.log" 2>/dev/null)" ""
has "no baseline in the APK: logged with unzip's exit" "$(cat "$T/log")" "(no baseline profile in the APK (unzip exit 11))"
no_tmp "no baseline in the APK"
rm -f "$T/no-baseline"

# No reference profile directory (installd makes one at install): profman isn't asked to create it.
touch "$T/no-ref-dir"
prun 29
has "no reference profile dir: status ends ok, by ProfileInstaller" "$(cst)" ", ProfileInstaller"
eq "no reference profile dir: profman not run" "$(cat "$T/profman.log" 2>/dev/null)" ""
has "no reference profile dir: logged" "$(cat "$T/log")" "(no $T/profiles/ref/com.example.panel)"
no_tmp "no reference profile dir"
rm -f "$T/no-ref-dir"

# No profman at either path.
rm -f "$T/apex/art/profman" "$T/apex/runtime/profman"
prun 29
has "no profman (API 29): status ends ok, by ProfileInstaller" "$(cst)" ", ProfileInstaller"
eq "no profman (API 29): nothing unzipped" "$(cat "$T/unzip.log" 2>/dev/null)" ""
eq "no profman (API 29): the ProfileInstaller broadcast" "$(broadcast)" 1
has "no profman (API 29): logged" "$(cat "$T/log")" "compile: no profman profile (no profman); ProfileInstaller's broadcast instead"
no_tmp "no profman (API 29)"
# A profman path that isn't executable doesn't count.
cp "$T/profman-fake" "$T/apex/runtime/profman"; chmod -x "$T/apex/runtime/profman"
prun 29
has "profman not executable: ProfileInstaller" "$(cst)" ", ProfileInstaller"
eq "profman not executable: not run" "$(cat "$T/profman.log" 2>/dev/null)" ""

# The fallback's own check stays: ProfileInstaller writes nothing and no reference is left: skipped.
touch "$T/pi-writes-nothing"
prun 31
eq "ProfileInstaller writes nothing: skipped, with its result" "$(cst)" "skipped: no profile (ProfileInstaller result=1)"
eq "ProfileInstaller writes nothing: no compile" "$(cat "$T/cmd.log" 2>/dev/null)" ""
rm -f "$T/pi-writes-nothing"

# The longest statuses (a 10-digit versionCode, the longer name) still fit a property's 91 bytes uncut.
echo 2147483646 > "$T/pm/com.example.panel"
prun 31
has "a 10-digit versionCode: the running status whole" "$(grep '^sys.glassworks.compile.status=running' "$T/setprop.log")" "versionCode 2147483647, 878 MB available, ProfileInstaller"
has "a 10-digit versionCode: the ok status whole" "$(cst)" "versionCode 2147483647, "
has "...ending with the profile's source" "$(cst)" ", ProfileInstaller"
rm -rf "$T"

# --- 2c. Manage's manual compile, through each bundle's agent and one-shot updater -----------------
fresh
mkdir -p "$T/data/files/update" "$T/bundle/services" "$T/stage/update"
printf 'MemAvailable:     900000 kB\n' > "$T/meminfo"
setp init.svc.glassworks_update stopped
setp sys.glassworks.update.status "ok: previous update"
setp ro.build.version.sdk 27
# Enforce the verifier contract, including its exact filename, uid and byte count. Only Android's
# interpreter path in again() differs on the host.
cat > "$T/boot/glassworks_verify" <<'VERIFY'
#!/bin/sh
src=$2/$3
[ "$2" = "$T/data" ] && [ "$4" = 10999 ] && [ -f "$src" ] && [ ! -L "$src" ] &&
  [ "$(stat -c %h "$src")" = 1 ] && [ "$(stat -c %s "$src")" = "$5" ] || exit 4
case "$1 $3" in
  "--move files/optimize") [ "$5" = 8 ] && [ ! -f "$T/wrong-owner" ] || exit 4 ;;
  "--copy files/update/pending.apk") ;;
  *) exit 4 ;;
esac
cp "$src" "$6" || exit 2
echo "$5 $(stat -c %Y "$src")"
if [ "$1" = --move ]; then rm "$src"; fi
VERIFY
chmod +x "$T/boot/glassworks_verify"
cp "$FA_DIR/glassworks_agent_lib.sh" "$T/bundle/services/agent_lib.sh"
sed "s|exec /system/bin/sh |exec $SH |" "$FA_DIR/glassworks_update.sh" > "$T/bundle/services/update.sh"
mock am 'case "$1" in broadcast)
  pkg=${5%%/*}; printf profile > "$T/profiles/cur/0/$pkg/primary.prof"
  echo "Broadcast completed: result=1" ;; esac'
mock cmd 'echo "$*" >> "$T/cmd.log"; echo Success'
kick() {
  GW_BOOT="$T/boot" GW_BUNDLE="$T/bundle" GW_SOURCE="bundle 1.2.3" GWA_BOOT_ID="$T/boot-id" GWU_STAGE="$T/stage/update" GWA_DIR="$T/agent" GWA_APP_DATA="$T/data" \
    "$SH" -c 'CONTRACT=1; . "$T/bundle/services/agent_lib.sh"; gw_announce_agent; optimize_request'
}
service() {
  GWU_DATA="$T/data" GWU_STAGE="$T/stage/update" GWU_BOOT_ID="$T/boot-id" GW_BOOT="$T/boot" GW_BUNDLE="$T/bundle" \
    GWU_COMPILE_DELAY=0 GWU_COMPILE_RETRY=0 GWU_COMPILE_TRIES=2 GWU_MEMINFO="$T/meminfo" GWU_CGROUPS="$T/no-cgroups" \
    GWU_PROFILES="$T/profiles" GWU_PROFMAN="$T/profman" "$SH" "$T/bundle/services/update.sh"
}
request_file="$T/data/files/optimize"
echo first-boot > "$T/boot-id"
ticket="$T/stage/update/optimize"
manual_request() { printf optimize > "$request_file"; kick; }
for frame in aqara-s1-plus dahua-vth5341g lululemon-mirror-1.1 shelly-wall-display-x1i shelly-wall-display-x2i \
  shelly-wall-display-xl sonoff-nspanel-pro-120 sonoff-nspanel-pro-gen2; do
  tools="$FA_DIR/../frames/$frame/tools"
  src="$tools/root"; if [ "$frame" = aqara-s1-plus ]; then src="$tools/radio"; fi
  for part in agent_lib update; do
    has "$frame: bundle includes shared $part" "$(cat "$src/frame-bundle.sh")" "services/$part.sh=\$FRAME_AGENT/glassworks_$part.sh"
  done
  has "$frame: agent polls Manage" "$(cat "$src/glassworks_agent.sh")" "  optimize_request"
  cp "$tools/root/glassworks_frame.sh" "$T/bundle/services/frame.sh"
  pkg=$(sed -n 's/^PKG=//p' "$T/bundle/services/frame.sh")
  mkdir -p "$T/profiles/cur/0/$pkg"
  echo 123 > "$T/pm/$pkg"
  rm -f "$T/cmd.log" "$T/props/ctl.start" "$T/setprop.log" "$T/props/sys.glassworks.compile.status"
  manual_request
  eq "$frame: capability names the running agent" "$(prop sys.glassworks.optimize.version)" "1:bundle 1.2.3"
  eq "$frame: starts only the updater" "$(prop ctl.start)" glassworks_update
  # init can lose a start. The next tap replaces the ticket, but one service consumes only one.
  manual_request
  eq "$frame: retry after a lost start" "$(grep -c '^ctl.start=' "$T/setprop.log")" 2
  service
  eq "$frame: only the installed package" "$(cat "$T/cmd.log")" "package compile -m speed-profile -f $pkg"
  has "$frame: version-bound progress" "$(cat "$T/setprop.log")" "running: manual, versionCode 123,"
  has "$frame: version-bound result" "$(cst)" "ok: manual, versionCode 123,"
  eq "$frame: no install status" "$(prop sys.glassworks.update.status)" "ok: previous update"
  if [ ! -e "$request_file" ] && [ ! -e "$ticket" ] && [ ! -e "$T/installed.apk" ]; then
    ok "$frame: consumed once, no install"
  else no "$frame: unexpected leftovers or install"; fi
done

rm -f "$T/cmd.log" "$T/props/ctl.start"
manual_request; echo second-boot > "$T/boot-id"; service
eq "a ticket from the previous boot expires immediately" "$(cat "$T/cmd.log" 2>/dev/null)" ""
rm -f "$T/cmd.log" "$T/props/ctl.start"
mock date 'echo "0+$(/bin/date +%s)"'
manual_request
eq "malformed clock never starts the service" "$(prop ctl.start)" ""
rm "$T/bin/date"
printf 'badinput' > "$request_file"; kick
printf 'optimize extra' > "$request_file"; kick; rm -f "$request_file"
ln -s "$T/meminfo" "$request_file"; kick; rm -f "$request_file"
touch "$T/wrong-owner"; manual_request; rm "$T/wrong-owner"
for offset in -130 130; do
  printf optimize > "$request_file"; touch -d "@$(( $(date +%s) + offset ))" "$request_file"; kick
done
setp init.svc.glassworks_update running; manual_request; setp init.svc.glassworks_update stopped
printf update > "$T/data/files/update/pending.apk"
setp sys.glassworks.update.status requested; setp init.svc.glassworks_update running
manual_request; setp sys.glassworks.update.status ""; setp init.svc.glassworks_update stopped
eq "invalid, old, future or busy: no service started" "$(prop ctl.start)" ""
chmod -x "$T/boot/glassworks_verify"; manual_request
eq "no verifier: no button" "$(prop sys.glassworks.optimize.version)" ""
chmod +x "$T/boot/glassworks_verify"
mv "$T/bundle/services/update.sh" "$T/old"; kick
eq "old updater: no button" "$(prop sys.glassworks.optimize.version)" ""
mv "$T/old" "$T/bundle/services/update.sh"
printf stale-apk > "$T/data/files/update/pending.apk"
manual_request; echo 10998 > "$T/pm-uid.$pkg"; service; rm "$T/pm-uid.$pkg"
echo '10999 1 second-boot' > "$ticket"; service
eq "changed uid or expired ticket: no compile" "$(cat "$T/cmd.log" 2>/dev/null)" ""
eq "a refused ticket never installs a leftover APK" "$(cat "$T/installed.apk" 2>/dev/null)" ""
manual_request; setp init.svc.glassworks_bundle running; service
eq "bundle started after pickup stops compilation" "$(cat "$T/cmd.log" 2>/dev/null)" ""
setp init.svc.glassworks_bundle stopped
manual_request; mkdir -p "$T/data/files/frame/bundle-in"; touch "$T/data/files/frame/bundle-in/manifest"; service
eq "unpacked bundle blocks compilation even before init starts" "$(cat "$T/cmd.log" 2>/dev/null)" ""
rm "$T/data/files/frame/bundle-in/manifest"
manual_request; setp sys.glassworks.bundle.staged 1.2.4; service
eq "staged bundle awaiting reboot blocks compilation" "$(cat "$T/cmd.log" 2>/dev/null)" ""
setp sys.glassworks.bundle.staged ""
rm -f "$T/cmd.log"
setp sys.glassworks.update.status "running: stale"
setp sys.glassworks.bundle.status "running: stale"
manual_request; service
has "dead services' stale properties don't block a new job" "$(cst)" "ok: manual, versionCode 123,"
setp sys.glassworks.update.status ""; setp sys.glassworks.bundle.status ""
rm -f "$T/cmd.log"
printf 'MemAvailable:     100000 kB\n' > "$T/meminfo"
manual_request; service
has "low memory: skip with version" "$(cst)" "skipped: manual, versionCode 123,"
has "low memory: reports why" "$(cst)" "low memory"
eq "low memory: never compiled" "$(cat "$T/cmd.log" 2>/dev/null)" ""
printf 'MemAvailable:     900000 kB\n' > "$T/meminfo"
mock cmd 'echo Failure'
manual_request; service
has "compiler failure: version-bound error" "$(cst)" "error: manual, versionCode 123,"
# Android 10: the same reference profile path as automatic optimization.
setp ro.build.version.sdk 29
mkdir -p "$T/profiles/ref/$pkg"
mock unzip 'printf baseline'
mock profman 'for arg in "$@"; do case "$arg" in --reference-profile-file=*) printf profile > "${arg#*=}" ;; esac; done'
cp "$T/bin/profman" "$T/profman"
mock cmd 'echo "$*" >> "$T/cmd.log"; echo Success'
echo 'setprop init.svc.glassworks_bundle running' >> "$T/profman"
manual_request; service
eq "bundle starting during profile preparation wins before cmd" "$(cat "$T/cmd.log" 2>/dev/null)" ""
setp init.svc.glassworks_bundle stopped
rm -f "$T/cmd.log"
cp "$T/bin/profman" "$T/profman"
manual_request; service
eq "manual: profman path" "$(cat "$T/cmd.log")" "package compile -m speed-profile -f --check-prof false $pkg"
# Requests already queued and made mid-compile both install once. The mock compiler raises requested
# and sleeps past the app's 30-second deadline unless the updater stops it first.
write_frame_conf
cp "$T/boot/glassworks_frame.sh" "$T/bundle/services/frame.sh"
echo 100 > "$T/pm/com.example.panel"
mkdir -p "$T/profiles/cur/0/com.example.panel"
printf update > "$T/data/files/update/pending.apk"
mv "$T/bin/pm" "$T/bin/pm-real"
mock pm 'if [ "$1" = install ]; then echo install >> "$T/order"; fi; exec "$T/bin/pm-real" "$@"'
mock cmd 'echo start >> "$T/order"; setprop persist.glassworks.compile_after_update off
  setprop sys.glassworks.update.status requested; exec sleep 45'
manual_request; setp init.svc.glassworks_update running
started=$SECONDS
service & worker=$!
for _ in {1..100}; do [ "$(prop sys.glassworks.update.status)" = requested ] && break; sleep 0.05; done
kick  # a new agent process, with none of the previous process's variables
wait "$worker"
setp init.svc.glassworks_update stopped
if (( SECONDS - started < 30 )); then ok "45 s compile yields before the APK expires"; else no "APK handoff missed 30 s deadline"; fi
eq "same service installs after a restarted agent" "$(tr '\n' ' ' < "$T/order")" "start install "
eq "update wins with its own status" "$(prop sys.glassworks.update.status)" "ok: com.example.panel 100 -> 101"
manual_request; printf optimize > "$request_file"; setp sys.glassworks.update.status requested; service
eq "already requested update discards ticket" "$(prop sys.glassworks.update.status)" "ok: com.example.panel 101 -> 102"
eq "install consumes a tap the agent hasn't seen yet" "$(cat "$request_file" 2>/dev/null)" ""
eq "no extra manual compile" "$(tr '\n' ' ' < "$T/order")" "start install install "
rm -f "$T/props/ctl.start" "$T/setprop.log"
setp sys.glassworks.update.status requested
kick
eq "fresh agent restarts an APK request missed by a dead one-shot" "$(prop ctl.start)" glassworks_update
kick; kick
cp "$T/data/files/update/pending.apk" "$T/new.apk"; mv "$T/new.apk" "$T/data/files/update/pending.apk"
kick; kick; kick
eq "a replacement APK has its own three attempts" "$(grep -c '^ctl.start=' "$T/setprop.log")" 6
for state in stopped ""; do
  setp sys.glassworks.update.status ""; kick
  setp init.svc.glassworks_update "$state"
  setp sys.glassworks.update.status requested
  : > "$T/setprop.log"
  for _ in {1..6}; do kick; done
  eq "lost starts (${state:-unset}): stop after three across agent restarts" "$(grep -c '^ctl.start=glassworks_update$' "$T/setprop.log")" 3
  eq "lost starts (${state:-unset}): one terminal failure" "$(grep -c '^sys.glassworks.update.status=error:' "$T/setprop.log")" 1
done
setp init.svc.glassworks_update stopped

# An update arrives while a profile tool is blocked. Skip only the post-install HOME delay.
mock sleep '[ "$1" = 3 ] || exec /bin/sleep "$@"'
mock cmd 'echo unexpected-compile >> "$T/order"'
mkdir -p "$T/profiles/ref/com.example.panel"
for step in profman broadcast; do
  setp sys.glassworks.update.status ""
  setp persist.glassworks.compile_after_update ""
  : > "$T/order"
  mock blocked 'echo profile >> "$T/order"; setprop persist.glassworks.compile_after_update off
    setprop sys.glassworks.update.status requested; exec sleep 9'
  if [ "$step" = profman ]; then
    cp "$T/bin/blocked" "$T/profman"
    manual_request
    expected="profile install "
  else
    setp ro.build.version.sdk 27
    mock am '[ "$1" != broadcast ] || exec "$T/bin/blocked"'
    expected="install profile install "
  fi
  started=$SECONDS
  service
  if (( SECONDS - started < 7 )); then ok "$step yields promptly"; else no "APK waited for $step"; fi
  eq "$step yields to the newer APK before cmd" "$(tr '\n' ' ' < "$T/order")" "$expected"
  no_tmp "$step handoff"
done
rm -rf "$T"

# --- 3. glassworks_firstboot.sh ------------------------------------------------------------------
fresh
write_frame_conf 0 "$T/old/.firstboot-done" 0 0
printf 'QAAAAfirstbootkey host@test\n' > "$T/boot/glassworks_adb_keys"
mkdir -p "$T/old"; touch "$T/old/.firstboot-done"
GW_BOOT="$T/boot" GWF_ROOT="$T/fb" GWF_ADB_KEYS="$T/adb/adb_keys" GWF_KMSG="$T/kmsg" \
  "$SH" "$FA_DIR/glassworks_firstboot.sh" >/dev/null 2>&1
eq "firstboot: skips when FIRSTBOOT_OLD_MARK exists" "$(cat "$T/settings.log" 2>/dev/null || true)" ""

rm -f "$T/old/.firstboot-done"
setp persist.sys.usb.config mtp
cat >> "$T/boot/glassworks_frame.sh" <<'EOF'
frame_firstboot_pre_adb() { echo "hook-reauth0" > "$T/pre-adb-hook"; }
EOF
GW_BOOT="$T/boot" GWF_ROOT="$T/fb" GWF_ADB_KEYS="$T/adb/adb_keys" GWF_KMSG="$T/kmsg" \
  "$SH" "$FA_DIR/glassworks_firstboot.sh" >/dev/null 2>&1
eq "firstboot: authorizes installer key" "$(cat "$T/adb/adb_keys")" "QAAAAfirstbootkey host@test"
eq "firstboot (replace_mtp=0): preserves mtp as mtp,adb" "$(prop persist.sys.usb.config)" "mtp,adb"
eq "firstboot (reauth=0): runs frame_firstboot_pre_adb on first boot when app missing" "$(cat "$T/pre-adb-hook")" hook-reauth0
has "firstboot: enables adb_enabled" "$(cat "$T/settings.log")" "put global adb_enabled 1"
has "firstboot: turns Wi-Fi on" "$(cat "$T/svc.log")" "wifi enable"
eq "firstboot: writes .firstboot-done" "$(test -f "$T/fb/.firstboot-done" && echo yes)" yes

: > "$T/settings.log"; rm -f "$T/pre-adb-hook"
GW_BOOT="$T/boot" GWF_ROOT="$T/fb" GWF_ADB_KEYS="$T/adb/adb_keys" GWF_KMSG="$T/kmsg" \
  "$SH" "$FA_DIR/glassworks_firstboot.sh" >/dev/null 2>&1
eq "firstboot (reauth=0): runs only once" "$(cat "$T/settings.log")" ""
eq "firstboot (reauth=0): does not re-run hook on subsequent boots" "$(test -e "$T/pre-adb-hook" && echo yes || echo no)" no
rm -rf "$T"

# Re-auth mode with frame_firstboot_pre_adb hook, FIRSTBOOT_REPLACE_MTP=1, and USB bounce
fresh
write_frame_conf 0 "" 1 1 1
cat >> "$T/boot/glassworks_frame.sh" <<'EOF'
frame_firstboot_pre_adb() { echo "hook-ran" > "$T/pre-adb-hook"; }
EOF
printf 'QAAAAkeyA host@test\n' > "$T/boot/glassworks_adb_keys"
setp persist.sys.usb.config mtp
setp sys.usb.config mtp
GW_BOOT="$T/boot" GWF_ROOT="$T/fb" GWF_ADB_KEYS="$T/adb/adb_keys" GWF_KMSG="$T/kmsg" \
  "$SH" "$FA_DIR/glassworks_firstboot.sh" >/dev/null 2>&1
eq "firstboot (reauth=1): calls frame_firstboot_pre_adb when app missing" "$(cat "$T/pre-adb-hook")" hook-ran
eq "firstboot (reauth=1): replaces mtp with adb" "$(prop persist.sys.usb.config)" adb
has "firstboot (usb bounce): bounces sys.usb.config through none" "$(cat "$T/setprop.log")" "sys.usb.config=none"
eq "firstboot (usb bounce): sets sys.usb.config to adb" "$(prop sys.usb.config)" adb

# Once app is installed and key hash matches, subsequent boots leave adb_enabled alone
echo 1 > "$T/pm/com.example.panel"
: > "$T/settings.log"; rm -f "$T/pre-adb-hook"
GW_BOOT="$T/boot" GWF_ROOT="$T/fb" GWF_ADB_KEYS="$T/adb/adb_keys" GWF_KMSG="$T/kmsg" \
  "$SH" "$FA_DIR/glassworks_firstboot.sh" >/dev/null 2>&1
eq "firstboot (reauth=1): skips when app installed and key unchanged" "$(cat "$T/settings.log")" ""
eq "firstboot (reauth=1): does not run pre_adb hook when app installed" "$(test -e "$T/pre-adb-hook" && echo yes || echo no)" no

# New installer key in boot image triggers re-authorization
printf 'QAAAAkeyB other@test\n' > "$T/boot/glassworks_adb_keys"
GW_BOOT="$T/boot" GWF_ROOT="$T/fb" GWF_ADB_KEYS="$T/adb/adb_keys" GWF_KMSG="$T/kmsg" \
  "$SH" "$FA_DIR/glassworks_firstboot.sh" >/dev/null 2>&1
has "firstboot (reauth=1): new boot key is added" "$(cat "$T/adb/adb_keys")" "QAAAAkeyB other@test"

# GW_DEV=1 prefers sibling glassworks_frame.sh over bundle/boot
mkdir -p "$T/dev-fb" "$T/signed-bundle/services"
cp "$FA_DIR/glassworks_firstboot.sh" "$T/dev-fb/firstboot.sh"
cp "$T/boot/glassworks_frame.sh" "$T/signed-bundle/services/frame.sh"
cat > "$T/dev-fb/glassworks_frame.sh" <<EOF
FIRSTBOOT_OLD_MARK=$T/dev-old-mark
EOF
touch "$T/dev-old-mark"
: > "$T/settings.log"
GW_DEV=1 GW_BOOT="$T/boot" GW_BUNDLE="$T/signed-bundle" GWF_ROOT="$T/fb2" GWF_ADB_KEYS="$T/adb/adb_keys" GWF_KMSG="$T/kmsg" \
  "$SH" "$T/dev-fb/firstboot.sh" >/dev/null 2>&1
eq "firstboot (GW_DEV=1): prefers sibling glassworks_frame.sh over bundle/boot" "$(cat "$T/settings.log")" ""
rm -rf "$T"

# --- 4. glassworks_agent_lib.sh ------------------------------------------------------------------
# 4a. Common helpers, time zone (adopt + off modes), Bluetooth address
fresh
"$SH" -c '
  CONTRACT=3; SOURCE="bundle 1.2.3"; DIR="$T/agent"; PUB_DIR="$T/pub"; APP_DATA="$T/data"; BOOT="$T/boot"
  . "'"$FA_DIR"'/glassworks_agent_lib.sh"
  gw_prepare_dir
  gw_announce_agent
  setp test.long "$(printf "%0100d" 0)"
  echo "ip4=$(hex_ip4 012BA8C0) net=$(ip4_net 192.168.43.1 24) ip6=$(ip6_canon 2001:db8::1)" > "$T/helpers.out"
'
eq "agent_lib: gw_announce_agent sets version" "$(prop sys.glassworks.agent.version)" 3
eq "agent_lib: gw_announce_agent sets source" "$(prop sys.glassworks.agent.source)" "bundle 1.2.3"
longv=$(prop test.long)
eq "agent_lib: setp truncates >91 bytes with ..." "${#longv}" 91
eq "agent_lib: address helpers" "$(cat "$T/helpers.out")" "ip4=192.168.43.1 net=192.168.43.0 ip6=2001:db8:0:0:0:0:0:1"

# Time zone: adopt mode vs explicit mode
setp persist.sys.timezone Antarctica/Casey
"$SH" -c '
  DIR="$T/agent"; TZ_ADOPT=1; TZ_ADOPT_SKIP=Antarctica/Casey; TZ_OFF_AS_NONE=0
  . "'"$FA_DIR"'/glassworks_agent_lib.sh"
  tz_check
'
eq "tz (adopt=1): skips vendor default" "$(prop persist.glassworks.timezone)" ""
eq "tz (adopt=1): reports none" "$(prop sys.glassworks.timezone.status)" "none: no time zone chosen"

setp persist.sys.timezone America/New_York
"$SH" -c '
  DIR="$T/agent"; TZ_ADOPT=1; TZ_ADOPT_SKIP=Antarctica/Casey; TZ_OFF_AS_NONE=0
  . "'"$FA_DIR"'/glassworks_agent_lib.sh"
  tz_check
'
eq "tz (adopt=1): adopts real zone" "$(prop persist.glassworks.timezone)" America/New_York
eq "tz (adopt=1): status ok" "$(prop sys.glassworks.timezone.status)" "ok America/New_York"

setp persist.glassworks.timezone "(off)"
"$SH" -c '
  DIR="$T/agent"; TZ_OFF_AS_NONE=1
  . "'"$FA_DIR"'/glassworks_agent_lib.sh"
  tz_check
'
eq "tz (off_as_none=1): (off) -> none: off" "$(prop sys.glassworks.timezone.status)" "none: off"

"$SH" -c '
  DIR="$T/agent"; TZ_OFF_AS_NONE=0
  . "'"$FA_DIR"'/glassworks_agent_lib.sh"
  tz_check
'
eq "tz (off_as_none=0): (off) -> error for legacy S1 contract" "$(prop sys.glassworks.timezone.status)" "error: '(off)' is not a time zone id"
rm -rf "$T"

# 4b. Captive portal: portal_has_nat6 auto-detection via $PROC_NET/ip6_tables_names
fresh
printf 'filter\nmangle\nraw\n' > "$T/net/ip6_tables_names"
touch "$T/no-ip6-nat"
"$SH" -c '
  DIR="$T/agent"; GWA_PROC_NET="$T/net"
  . "'"$FA_DIR"'/glassworks_agent_lib.sh"
  echo "$(portal_families)" > "$T/fam.out"
  portal_check
'
eq "portal: detects missing ip6tables nat from ip6_tables_names" "$(cat "$T/fam.out")" 4
eq "portal (no ip6 nat): portal_check succeeds with off" "$(prop sys.glassworks.portal.status)" off

printf 'filter\nnat\n' > "$T/net/ip6_tables_names"
rm -f "$T/no-ip6-nat"
"$SH" -c '
  DIR="$T/agent"; GWA_PROC_NET="$T/net"
  . "'"$FA_DIR"'/glassworks_agent_lib.sh"
  echo "$(portal_families)" > "$T/fam.out"
'
eq "portal: includes family 6 when ip6_tables_names lists nat" "$(cat "$T/fam.out")" "4 6"
rm -rf "$T"

# 4c. RRO overlays: custom partition dir (/vendor/overlay), multi-overlay + in-place atomic APK swap
fresh
: > "$T/busybox"
printf 'HN-V1' > "$T/bundle/hotspot-name.apk"
printf 'EX-V1' > "$T/bundle/extra-ui.apk"
"$SH" -c '
  DIR="$T/agent"; RBUNDLE="$T/bundle"; BOOT="$T/boot"
  GWA_MODULES="$T/mods"; GWA_MAGISK_BB="$T/busybox"; GWA_OV_LIVE="$T/live"
  OV_MOD_ID=test_overlays; OV_PART_DIR=system/vendor/overlay
  OV_ENTRIES="hotspot-name.apk:TestHotspot extra-ui.apk:TestExtra"
  HN_PKG=com.example.overlay.hotspot; HN_OVERLAY_NAME=TestHotspot
  . "'"$FA_DIR"'/glassworks_agent_lib.sh"
  ov_apply
'
M="$T/mods/test_overlays"
eq "overlays: installs hotspot overlay under custom OV_PART_DIR" "$(cat "$M/system/vendor/overlay/TestHotspot/TestHotspot.apk")" HN-V1
eq "overlays: installs extra overlay under custom OV_PART_DIR" "$(cat "$M/system/vendor/overlay/TestExtra/TestExtra.apk")" EX-V1
eq "overlays: reports glassworks after a restart" "$(prop sys.glassworks.hotspot_name.status)" "glassworks after a restart"

# Updating bytes with same overlay set swaps APK in place (preserving module dir inode)
ino1=$(python3 -c 'import os,sys; print(os.stat(sys.argv[1]).st_ino)' "$M")
printf 'HN-V2' > "$T/bundle/hotspot-name.apk"
"$SH" -c '
  DIR="$T/agent"; RBUNDLE="$T/bundle"; BOOT="$T/boot"
  GWA_MODULES="$T/mods"; GWA_MAGISK_BB="$T/busybox"; GWA_OV_LIVE="$T/live"
  OV_MOD_ID=test_overlays; OV_PART_DIR=system/vendor/overlay
  OV_ENTRIES="hotspot-name.apk:TestHotspot extra-ui.apk:TestExtra"
  HN_PKG=com.example.overlay.hotspot; HN_OVERLAY_NAME=TestHotspot
  . "'"$FA_DIR"'/glassworks_agent_lib.sh"
  ov_apply
'
ino2=$(python3 -c 'import os,sys; print(os.stat(sys.argv[1]).st_ino)' "$M")
eq "overlays: in-place update writes new APK" "$(cat "$M/system/vendor/overlay/TestHotspot/TestHotspot.apk")" HN-V2
eq "overlays: in-place update keeps module dir inode" "$ino2" "$ino1"

# OV_ALLOW_BOOT=0 ignores boot-image APKs; OV_ALLOW_BOOT=1 uses them
printf 'HN-BOOT' > "$T/boot/hotspot-name.apk"
"$SH" -c '
  DIR="$T/agent"; RBUNDLE=""; BOOT="$T/boot"
  GWA_MODULES="$T/mods"; GWA_MAGISK_BB="$T/busybox"; GWA_OV_LIVE="$T/live"
  OV_MOD_ID=test_overlays; OV_PART_DIR=system/vendor/overlay
  OV_ENTRIES="hotspot-name.apk:TestHotspot"
  OV_ALLOW_BOOT=0; HN_PKG=com.example.overlay.hotspot; HN_OVERLAY_NAME=TestHotspot
  . "'"$FA_DIR"'/glassworks_agent_lib.sh"
  ov_apply
'
eq "overlays: OV_ALLOW_BOOT=0 ignores boot APK and removes module" "$(test -e "$M" && echo exists || echo gone)" gone
rm -rf "$T"

# 4c'. OV_FLAT=1 (Android 8.x: idmap --scan reads only the top level of /vendor/overlay) + HN_LIVE_LIST status
fresh
: > "$T/busybox"
printf 'HN-V1' > "$T/bundle/hotspot-name.apk"
mkdir -p "$T/live"
flat() {
  "$SH" -c '
    DIR="$T/agent"; RBUNDLE="$T/bundle"; BOOT="$T/boot"
    GWA_MODULES="$T/mods"; GWA_MAGISK_BB="$T/busybox"; GWA_OV_LIVE="$T/live"
    OV_MOD_ID=test_overlays; OV_PART_DIR=system/vendor/overlay; OV_FLAT=1
    OV_ENTRIES="hotspot-name.apk:TestHotspot"
    HN_PKG=com.example.overlay.hotspot; HN_OVERLAY_NAME=TestHotspot; HN_LIVE_LIST="$T/overlays.list"
    . "'"$FA_DIR"'/glassworks_agent_lib.sh"
    ov_apply
  '
}
flat
M="$T/mods/test_overlays"
eq "overlays flat: APK sits directly in OV_PART_DIR" "$(ls -A "$M/system/vendor/overlay")" TestHotspot.apk
eq "overlays flat: module APK content" "$(cat "$M/system/vendor/overlay/TestHotspot.apk")" HN-V1
eq "overlays flat: not in overlays.list -> after a restart" "$(prop sys.glassworks.hotspot_name.status)" "glassworks after a restart"
cp "$T/bundle/hotspot-name.apk" "$T/live/TestHotspot.apk"
printf '%s\n' "$T/live/TestHotspot.apk /data/resource-cache/x@idmap" > "$T/overlays.list"
ino1=$(python3 -c 'import os,sys; print(os.stat(sys.argv[1]).st_ino)' "$M")
printf 'HN-V2' > "$T/bundle/hotspot-name.apk"
flat
eq "overlays flat: listed in overlays.list -> glassworks" "$(prop sys.glassworks.hotspot_name.status)" glassworks
eq "overlays flat: in-place update writes new APK" "$(cat "$M/system/vendor/overlay/TestHotspot.apk")" HN-V2
eq "overlays flat: in-place update keeps module dir inode" "$(python3 -c 'import os,sys; print(os.stat(sys.argv[1]).st_ino)' "$M")" "$ino1"
printf '%s\n' "$T/live/TestHotspot.apk.old /data/resource-cache/x@idmap" > "$T/overlays.list"
flat
eq "overlays flat: a near-miss line in overlays.list doesn't count" "$(prop sys.glassworks.hotspot_name.status)" "glassworks after a restart"
rm -rf "$T"

# 4d. take_app_file: pure-shell fallback vs APP_FILE_REQUIRE_VERIFY=1
fresh
mkdir -p "$T/data/files/sub"
printf 'hello' > "$T/data/files/sub/req"
"$SH" -c '
  DIR="$T/agent"; APP_DATA="$T/data"; VERIFY="$T/missing_verify"; APP_FILE_REQUIRE_VERIFY=1
  . "'"$FA_DIR"'/glassworks_agent_lib.sh"
  take_app_file sub/req max:32 "$T/agent/out"; echo "$?|$WHY" > "$T/take.out"
'
eq "take_app_file: APP_FILE_REQUIRE_VERIFY=1 fails without verifier" "$(cat "$T/take.out")" "2|no glassworks_verify in the boot image"

"$SH" -c '
  DIR="$T/agent"; APP_DATA="$T/data"; VERIFY="$T/missing_verify"; APP_FILE_REQUIRE_VERIFY=0
  . "'"$FA_DIR"'/glassworks_agent_lib.sh"
  take_app_file sub/req max:32 "$T/agent/out" move; echo "$?" > "$T/take.rc"
'
eq "take_app_file: fallback copies valid app file" "$(cat "$T/take.rc")|$(cat "$T/agent/out")" "0|hello"
eq "take_app_file: fallback move deletes source" "$(test -e "$T/data/files/sub/req" && echo exists || echo gone)" gone

ln -s /etc/hosts "$T/data/files/sub/req"
"$SH" -c '
  DIR="$T/agent"; APP_DATA="$T/data"; VERIFY="$T/missing_verify"; APP_FILE_REQUIRE_VERIFY=0
  . "'"$FA_DIR"'/glassworks_agent_lib.sh"
  take_app_file sub/req max:32 "$T/agent/out"; echo "$?|$WHY" > "$T/take.out"
'
eq "take_app_file: fallback refuses symlink" "$(cat "$T/take.out")" "2|req refused: symlink"
rm -rf "$T"

# 4e. adb_sleep: wakes immediately when an app ADB request is waiting, and handles 0
fresh
mkdir -p "$T/data/files/adb"
waited=$("$SH" -c '
  DIR="$T/agent"; APP_DATA="$T/data"
  . "'"$FA_DIR"'/glassworks_agent_lib.sh"
  seconds=0
  sleep() { seconds=$((seconds + $1)); }
  adb_sleep 0 || exit 1
  : > "$T/data/files/adb/request"
  adb_sleep 10 && echo "$seconds"
')
eq "adb_sleep: wakes immediately when request exists" "$waited" 0
rm -rf "$T"

# 4e2. adb_build repairs the key folder's owner and mode (panels set up before 1.1.5 never ran firstboot's folder setup)
fresh
mock chown 'printf "%s\n" "$*" >> "$T/chown.log"'
mock chmod 'printf "%s\n" "$*" >> "$T/chmod.log"'
mock restorecon 'printf "%s\n" "$*" >> "$T/restorecon.log"'
"$SH" -c '
  DIR="$T/agent"; GWA_ADB_KEYS="$T/adb/adb_keys"
  . "'"$FA_DIR"'/glassworks_agent_lib.sh"
  adb_build "" "QAAAAnewkey host@test" && adb_write "$ADB_KEYS.gw.tmp"
'
has "adb folder: adb_build chowns key folder to system:shell" "$(grep -x "system:shell $T/adb" "$T/chown.log" 2>/dev/null)" "system:shell $T/adb"
has "adb folder: adb_build sets key folder mode 2750" "$(grep -x "2750 $T/adb" "$T/chmod.log" 2>/dev/null)" "2750 $T/adb"
has "adb folder: adb_build relabels key folder" "$(grep -x "$T/adb" "$T/restorecon.log" 2>/dev/null)" "$T/adb"
# ...and so does adb_restore, which every frame's agent runs at its start: with no key missing, and with no boot keys at all
mkdir -p "$T/boot"
K1="$(python3 -c 'import base64; print(base64.b64encode(b"\x40\x00\x00\x00" + bytes(range(256))*2 + bytes(8)).decode())') kiln@test"
K2="$(python3 -c 'import base64; print(base64.b64encode(b"\x40\x00\x00\x00" + bytes(512) + bytes(8)).decode())') laptop@test"
echo "$K1" > "$T/adb/adb_keys"
for keys in none same; do
  [ $keys = none ] || cp "$T/adb/adb_keys" "$T/boot/glassworks_adb_keys"
  : > "$T/chown.log"; : > "$T/chmod.log"; : > "$T/restorecon.log"
  "$SH" -c '
    DIR="$T/agent"; BOOT="$T/boot"; GWA_ADB_KEYS="$T/adb/adb_keys"
    . "'"$FA_DIR"'/glassworks_agent_lib.sh"
    adb_restore
  '
  has "adb folder: adb_restore chowns key folder (boot keys: $keys)" "$(grep -x "system:shell $T/adb" "$T/chown.log")" "system:shell $T/adb"
  has "adb folder: adb_restore sets key folder mode (boot keys: $keys)" "$(grep -x "2750 $T/adb" "$T/chmod.log")" "2750 $T/adb"
  has "adb folder: adb_restore relabels key folder (boot keys: $keys)" "$(grep -x "$T/adb" "$T/restorecon.log")" "$T/adb"
  eq "adb folder: adb_restore leaves the keys alone (boot keys: $keys)" "$(cat "$T/adb/adb_keys")" "$K1"
done
# A folder that can't be repaired doesn't stop a removal or the installer key's return, but a key isn't added to it
mock chown 'for a; do :; done; [ "$a" != "$T/adb" ]'
mock service 'exit 0'
export K1 K2
"$SH" -c '
  DIR="$T/agent"; BOOT="$T/boot"; PUB_DIR="$T/pub"; GWA_ADB_KEYS="$T/adb/adb_keys"; GWA_ADB_SETTLE=0
  . "'"$FA_DIR"'/glassworks_agent_lib.sh"
  f2=$(adb_fp "$K2")
  : > "$ADB_KEYS"; adb_restore; cp "$ADB_KEYS" "$T/restored"
  echo "$K2" >> "$ADB_KEYS"; adb_remove 1 "$f2"; cp "$T/pub/adb-result" "$T/removed"; cp "$ADB_KEYS" "$T/left"
  echo "$(date +%s).000 $f2 $K2" > "$ADB_ASK"; adb_allow 2 "$f2"
'
eq "adb folder unrepairable: adb_restore still puts the installer key back" "$(cat "$T/restored")" "$K1"
eq "adb folder unrepairable: adb_remove still removes a key" "$(cat "$T/removed")" "1 ok removed"
eq "adb folder unrepairable: adb_remove leaves the other keys" "$(cat "$T/left")" "$K1"
eq "adb folder unrepairable: adb_allow says so" "$(cat "$T/pub/adb-result")" "2 error couldn't repair the adb key folder"
eq "adb folder unrepairable: adb_allow adds nothing" "$(cat "$T/adb/adb_keys")" "$K1"
rm -rf "$T"

# 4e3. adb_build falls back to uid 1000:2000 when system:shell is refused
fresh
mock chown 'printf "%s\n" "$*" >> "$T/chown.log"; case "$1" in system:shell) exit 1 ;; esac'
"$SH" -c '
  DIR="$T/agent"; GWA_ADB_KEYS="$T/adb/adb_keys"
  . "'"$FA_DIR"'/glassworks_agent_lib.sh"
  adb_build "" "QAAAAnewkey host@test"
'
has "adb folder: adb_build falls back to 1000:2000 for key folder" "$(grep -x "1000:2000 $T/adb" "$T/chown.log" 2>/dev/null)" "1000:2000 $T/adb"
rm -rf "$T"

# 4e4. Every key that has access is on Manage's list, whatever its computer is called. adbd cuts a key line at a space or
# a tab and ignores a carriage return, so those are keys too; a name the app can't show is left out, not the key.
fresh
mkey() { python3 -c 'import base64, sys; s=int(sys.argv[1]); print(base64.b64encode(b"\x40\x00\x00\x00" + bytes((s * 7 + i) % 256 for i in range(520))).decode())' "$1"; }
KA=$(mkey 1); KL=$(mkey 2); KT=$(mkey 3); KC=$(mkey 4); KX=$(mkey 5); KP=$(mkey 6); KN=$(mkey 7); KE=$(mkey 8)
N64=$(printf 'a%.0s' $(seq 64)); export KA KL KT KC KX KP KN KE N64
mkdir -p "$T/adb"
{ printf '%s José@PC\n' "$KA"; printf '%s %sb\n' "$KL" "$N64"; printf '%s\ttab@pc\n' "$KT"; printf '%s\r\n' "$KC"
  printf '%s \033[31mred@pc\n' "$KX"; printf '%s ana@laptop\n' "$KP"; printf '%s %s\n' "$KN" "$N64"; printf '%s\n' "$KE"; echo "not-a-key me@laptop"; } > "$T/adb/adb_keys"
adblib() { "$SH" -c 'DIR="$T/agent"; BOOT="$T/boot"; PUB_DIR="$T/pub"; GWA_ADB_KEYS="$T/adb/adb_keys"; GWA_ADB_SETTLE=0
  . "'"$FA_DIR"'/glassworks_agent_lib.sh"; '"$1"; }
listed() { grep -c "^added [0-9A-F:]* $1\$" "$T/pub/adb-keys"; }
adblib 'adb_list force'
eq "adb names: all 8 keys are listed, and nothing else" "$(wc -l < "$T/pub/adb-keys" | tr -d ' ')" 8
eq "adb names: a name with an accent: listed, without the name" "$(listed "$KA")" 1
eq "adb names: a 65 letter name: listed, without the name" "$(listed "$KL")" 1
eq "adb names: a tab before the name: listed with it" "$(listed "$KT tab@pc")" 1
eq "adb names: a carriage return at the end: listed" "$(listed "$KC")" 1
eq "adb names: control characters in the name: listed, without the name" "$(listed "$KX")" 1
eq "adb names: a plain name is kept" "$(listed "$KP ana@laptop")" 1
eq "adb names: a 64 letter name is kept" "$(listed "$KN $N64")" 1
eq "adb names: a key without a name is listed" "$(listed "$KE")" 1
cp "$T/adb/adb_keys" "$T/before"
adblib 'adb_remove 1 "$(adb_fp "$KP ana@laptop")"'
eq "adb names: removing one key leaves every other line as it was" "$(cat "$T/adb/adb_keys")" "$(grep -v ana@laptop "$T/before")"
adblib 'for k in "$KA" "$KL" "$KT" "$KC" "$KX"; do adb_remove 2 "$(adb_fp "$k")"; cat "$PUB_DIR/adb-result"; done > "$T/removed"'
eq "adb names: each of them can be removed" "$(sort -u "$T/removed")/$(wc -l < "$T/removed" | tr -d ' ')" "2 ok removed/5"
eq "adb names: ...and is gone, the others as they were" "$(cat "$T/adb/adb_keys")" "$(tail -n 3 "$T/before")"
adblib 'adb_heard "$(date +%s).100  100  900 D AdbDebuggingManager: Received public key: $KA José@PC"; cut -d" " -f3- "$PUB_DIR/adb-asking" > "$T/asked"'
eq "adb names: a computer with an accent in its name can ask" "$(cat "$T/asked")" "$KA"
adblib 'adb_heard "$(date +%s).200  100  900 D AdbDebuggingManager: Received public key: $KL ${N64}b"; cut -d" " -f3- "$PUB_DIR/adb-asking" > "$T/asked"'
eq "adb names: ...so can one with 65 letters" "$(cat "$T/asked")" "$KL"
mkdir -p "$T/boot"; printf '%s José@PC\n' "$KA" > "$T/boot/glassworks_adb_keys"
adblib adb_restore
eq "adb names: the installer's key goes back in whatever its name" "$(tail -n 1 "$T/adb/adb_keys")" "$KA"
rm -rf "$T"

# 4e5. A question that arrives while an Allow is being answered isn't lost, and Android's dialog for it isn't closed.
fresh
mkdir -p "$T/adb"; : > "$T/adb/adb_keys"
# Android's answer to one computer; meanwhile the follower hears another one, as it does in its own process.
mock service '[ -f "$T/late" ] || exit 0; read -r f k < "$T/late"; rm -f "$T/late"; n=$(date +%s)
printf "%s.500 %s %s\n" "$n" "$f" "$k" > "$T/agent/adb-asking"; printf "%s %s %s\n" "$n" "$f" "$k" > "$T/pub/adb-asking"'
mock dumpsys 'case "$1" in power) echo "  mWakefulness=Awake" ;; window) echo "  mCurrentFocus=Window{1 u0 com.android.systemui/com.android.systemui.usb.UsbDebuggingActivity}" ;; esac'
mock input 'echo "$*" >> "$T/input.log"'
FA=$(adblib 'adb_fp "$KA"'); FB=$(adblib 'adb_fp "$KP"'); export FA FB
for how in allow once; do
  : > "$T/adb/adb_keys"; rm -f "$T/agent/adb-dialog" "$T/input.log"; echo "$FB $KP ana@laptop" > "$T/late"
  once=""; [ $how = allow ] || once=once
  adblib 'printf "%s.100 %s %s\n" "$(date +%s)" "$FA" "$KA" > "$ADB_ASK"; adb_allow 7 "$FA" '"$once"'; adb_dialog_close'
  has "adb question during '$how': the first computer is answered" "$(cat "$T/pub/adb-result")" "7 ok "
  eq "adb question during '$how': the new one is still asking" "$(cut -d' ' -f2- "$T/agent/adb-asking" 2>/dev/null)" "$FB $KP ana@laptop"
  eq "adb question during '$how': ...and on the page" "$(cut -d' ' -f2- "$T/pub/adb-asking")" "$FB $KP ana@laptop"
  eq "adb question during '$how': its dialog is left open" "$(cat "$T/input.log" 2>/dev/null)" ""
  eq "adb question during '$how': nothing left behind" "$(ls "$T/agent" | grep -c 'adb-asking\.')" 0
done
# One that arrives after the answered record is gone, before the page's copy is emptied: published again.
adblib 'printf "%s.100 %s %s\n" "$(date +%s)" "$FA" "$KA" > "$ADB_ASK"
  adb_put() { cat > "$PUB_DIR/$1"; [ -f "$T/once" ] && return 0; : > "$T/once"; echo "1800000000.250 $FB $KP ana@laptop" > "$ADB_ASK"; }
  adb_answered "$FA"'
eq "adb question while the page is emptied: published again, in whole seconds" "$(cat "$T/pub/adb-asking")" "1800000000 $FB $KP ana@laptop"
adblib 'printf "%s.100 %s %s\n" "$(date +%s)" "$FA" "$KA" > "$ADB_ASK"; adb_allow 8 "$FA"; adb_dialog_close'
eq "adb Allow with nobody else asking: no longer asking" "$(ls "$T/agent" | grep -c '^adb-asking')/$(wc -c < "$T/pub/adb-asking" | tr -d ' ')" 0/0
eq "adb Allow with nobody else asking: Android's dialog is closed" "$(cat "$T/input.log" 2>/dev/null)" "keyevent 4"
rm -rf "$T"

# 4f. SELinux labeling of $PUB_DIR (Android 10+ Enforcing: untrusted_app can open system_file, not system_data_file)
fresh
mock chcon 'printf "%s\n" "$*" >> "$T/chcon.log"'
printf 'none - 0 -\n' > "$T/pub/frame-bundle"
ln -s /etc/hosts "$T/pub/sneaky"
"$SH" -c '
  DIR="$T/agent"; PUB_DIR="$T/pub"
  . "'"$FA_DIR"'/glassworks_agent_lib.sh"
  gw_prepare_dir
  printf "hello\n" | adb_put adb-asking
'
chcon_out=$(cat "$T/chcon.log" 2>/dev/null || true)
has "pub label: gw_prepare_dir labels PUB_DIR as system_file" "$chcon_out" "u:object_r:system_file:s0 $T/pub"
has "pub label: gw_prepare_dir relabels existing frame-bundle" "$chcon_out" "u:object_r:system_file:s0 $T/pub/frame-bundle"
eq "pub label: gw_prepare_dir skips symlinks in PUB_DIR" "$(grep -c sneaky "$T/chcon.log" 2>/dev/null || true)" "0"
has "pub label: adb_put labels staged file before rename" "$chcon_out" "u:object_r:system_file:s0 $T/pub/.adb-asking.tmp"
rm -rf "$T"

# Shutdown uses the real handler, with synthetic mountinfo and no privileged operations.
fresh
write_frame_conf
mkdir -p "$T/root-owned/run" "$T/bundle/services" "$T/proc/self/ns" "$T/proc/1/ns" "$T/data" "$T/fs"
echo "$T/bundle 1.0.0" > "$T/root-owned/run/active"
echo "100.50 0.00" > "$T/proc/uptime"
mkproc() {
  mkdir -p "$T/proc/$1"
  printf '%s\n' "$2" > "$T/proc/$1/comm"
  printf 'Name:\t%s\nPPid:\t%s\nUid:\t%s\t%s\t%s\t%s\n' "$2" "$3" "$4" "$4" "$4" "$4" > "$T/proc/$1/status"
  printf '%s\n' "$5" > "$T/proc/$1/exe.target"
}
mkfile() { mkdir -p "${1%/*}"; : > "$1"; }
mock pidof 'if [ "$1" = magiskd ] && [ -s "$T/pids" ]; then cat "$T/pids"; else exit 1; fi'
mock magisk 'if [ "$1" = --path ] && [ -s "$T/magisk.path" ]; then cat "$T/magisk.path"; else exit 1; fi'
mock stat 'case "$2" in
  %u) echo 0 ;;
  %d) [ "$3" = "$T/data" ] && echo 5 || echo 9 ;;
  %d:%i)
    if [ -s "$T/stat.map" ]; then
      v=$(awk -v p="$3" "\$1==p{print \$2; exit}" "$T/stat.map")
      [ -n "$v" ] && { echo "$v"; exit 0; }
    fi
    echo 5:27 ;;
  *) echo 0 ;;
esac'
mock readlink 'case "$1" in
  */exe) cat "$1.target" 2>/dev/null || exit 1 ;;
  */self/ns/mnt) cat "$T/ns.self" 2>/dev/null || echo "mnt:[4026531840]" ;;
  */1/ns/mnt) cat "$T/ns.init" 2>/dev/null || echo "mnt:[4026531840]" ;;
  *) exit 1 ;;
esac'
mock umount '[ ! -f "$T/slow" ] || sleep 0.1
echo "$*" >> "$T/actions"
if [ -f "$T/stack_on_plain" ] && [ "$1" = /product/overlay/GlassworksHotspotName/GlassworksHotspotName.apk ]; then
  echo "99 0 179:15 /foreign /product/overlay/GlassworksHotspotName/GlassworksHotspotName.apk ro - ext4 fake ro" >> "$T/proc/self/mountinfo"
  exit 1
fi
if [ -f "$T/busy_first" ] && [ "$1" = /product/overlay/GlassworksHotspotName/GlassworksHotspotName.apk ]; then exit 1; fi
if [ -f "$T/fail_first" ] && { [ "$1" = /product/overlay/GlassworksHotspotName/GlassworksHotspotName.apk ] || [ "$2" = /product/overlay/GlassworksHotspotName/GlassworksHotspotName.apk ]; }; then exit 1; fi
if [ -f "$T/hang" ]; then exec sleep 10; fi'
cat > "$T/bin/bb" <<'MOCK'
#!/bin/sh
cmd=$1; shift
case "$cmd" in
  kill)
    echo "$*" >> "$T/actions"
    if [ "$1" = -KILL ] && [ -f "$T/real_kill" ]; then /bin/kill "$@" 2>/dev/null || true; fi
    if [ "$1" = -KILL ] && [ ! -f "$T/stay" ]; then rm -rf "$T/proc/$2"; fi ;;
  sleep)
    if [ -f "$T/tick_uptime" ]; then
      awk '{printf "%.2f %.2f\n", $1 + 0.30, $2}' "$T/proc/uptime" > "$T/proc/uptime.tmp" && mv "$T/proc/uptime.tmp" "$T/proc/uptime"
      echo tick >> "$T/ticks"
    fi
    exec sleep 0.01 ;;
  timeout)
    sig=""
    if [ "${1:-}" = -s ]; then sig="-s $2"; shift 2; fi
    dur=$1; shift
    if [ "${1:-}" = /system/bin/sh ]; then shift; exec /usr/bin/timeout --foreground $sig "$dur" "$SH" "$@"; fi
    exec /usr/bin/timeout --foreground $sig "$dur" "$@" ;;
  awk) exec awk "$@" ;;
  *) exit 1 ;;
esac
MOCK
chmod +x "$T/bin/bb"
sed -e "s|^proc=/proc\$|proc=$T/proc|" -e "s|^data_root=/data\$|data_root=$T/data|" -e 's|^dst_root=""$|dst_root='"$T"'/fs|' \
  "$FA_DIR/glassworks_agent_lib.sh" > "$T/lib"

reset_xl_fs() {
  rm -rf "$T/data" "$T/fs" "$T/stat.map" "$T/ns.self" "$T/ns.init"
  mkdir -p "$T/data" "$T/fs"
  : > "$T/stat.map"
  mkfile "$T/data/glassworks/bundle/current/bootanimation.zip"
  mkfile "$T/fs/odm/media/bootanimation.zip"
  mkfile "$T/data/adb/modules/glassworks_xl_overlays/system/product/overlay/GlassworksBootStrings/GlassworksBootStrings.apk"
  mkfile "$T/fs/product/overlay/GlassworksBootStrings/GlassworksBootStrings.apk"
  mkfile "$T/data/adb/modules/glassworks_xl_overlays/system/product/overlay/GlassworksHotspotName/GlassworksHotspotName.apk"
  mkfile "$T/fs/product/overlay/GlassworksHotspotName/GlassworksHotspotName.apk"
}
# Real XL mountinfo shape: /data on 179:15, /system/bin/dpm on tmpfs 0:17 (must stay),
# both XL overlays and bootanimation on 179:15 (must detach), plus foreign/adbd/stacked rows.
reset_xl_mountinfo() {
  cat > "$T/proc/self/mountinfo" <<'EOF'
1 0 179:15 / /data rw - ext4 /dev/block/by-name/userdata rw,dirsync,discard
2 0 179:15 /glassworks/bundle/current/bootanimation.zip /odm/media/bootanimation.zip ro - ext4 /dev/block/by-name/userdata ro
3 0 0:17 /glassworks/dpm /system/bin/dpm ro - tmpfs tmpfs ro
4 0 179:15 /adb/modules/glassworks_xl_overlays/system/product/overlay/GlassworksBootStrings/GlassworksBootStrings.apk /product/overlay/GlassworksBootStrings/GlassworksBootStrings.apk ro - ext4 /dev/block/by-name/userdata ro
5 0 179:15 /adb/modules/glassworks_xl_overlays/system/product/overlay/GlassworksHotspotName/GlassworksHotspotName.apk /product/overlay/GlassworksHotspotName/GlassworksHotspotName.apk ro - ext4 /dev/block/by-name/userdata ro
6 0 179:15 /adb/modules/other/system/product/overlay/Other.apk /product/overlay/Other.apk ro - ext4 /dev/block/by-name/userdata ro
7 0 179:15 /adb/modules/glassworks_adbd_auth/system/bin/adbd /system/bin/adbd ro - ext4 /dev/block/by-name/userdata ro
8 0 179:15 /glassworks/dev/bootanimation.zip /data/other rw - ext4 /dev/block/by-name/userdata rw
9 0 179:16 /glassworks/dev/bootanimation.zip /system/media/bootanimation.zip ro - ext4 /dev/block/by-name/userdata ro
10 0 179:15 /glassworks/dev/bootanimation.zip /oem/media/bootanimation.zip ro - ext4 /dev/block/by-name/userdata ro
11 0 179:15 /other /oem/media/bootanimation.zip ro - ext4 /dev/block/by-name/userdata ro
EOF
}
write_test_agent() {
  cat > "$T/bundle/services/agent.sh" <<'EOF'
BOOT=${GW_TEST_BOOT:-/debug_ramdisk}
OV_MOD_ID=${GW_TEST_MOD:-glassworks_xl_overlays}
OV_PART_DIR=${GW_TEST_PART:-system/product/overlay}
OV_ENTRIES=${GW_TEST_ENTRIES:-"hotspot-name.apk:GlassworksHotspotName boot-strings.apk:GlassworksBootStrings"}
OV_FLAT=${GW_TEST_FLAT:-}
ANIM_DST=${GW_TEST_ANIM:-/odm/media/bootanimation.zip}
CONTRACT=1
. "$T/lib"
loops_stop() { echo loops >> "$T/stopped"; }
gw_announce_agent
if [ -f "$T/nspanel_trap" ]; then
  HAS_RADIO=1
  zr_stop() { echo radio >> "$T/stopped"; }
  . "$T/nspanel_trap"
fi
if [ -f "$T/s1_real_fns" ]; then
  FW_DIR="$T/s1fw"; mkdir -p "$FW_DIR"; echo "stock abc 1" > "$FW_DIR/in-progress"
  APP_FW_REQ=fw-request
  TAKE_MTIME=$(date +%s)
  take_app_file() { printf 'stock 0123456789abcdef\n' > "$3"; return 0; }
  fwstat() { :; }
  fw_targets() { :; }
  fw_do() {
    touch "$T/ready"
    sleep 0.2
    echo flashed > "$T/flashed"
  }
  fw_recover() {
    touch "$T/ready"
    sleep 0.2
    echo recovered > "$T/recovered"
  }
  . "$T/s1_real_fns"
  if [ -f "$T/s1_run_recover" ]; then
    fw_init
  else
    fw_request
  fi
  touch "$T/ready_after"
  gw_sleep 20
  exit 0
fi
if [ -f "$T/subshell_test" ]; then
  ( touch "$T/sub_ready"; sleep 20 & wait "$!" ) &
  echo "$!" > "$T/sub_pid"
  touch "$T/ready"
  gw_sleep 20
  exit 0
fi
touch "$T/ready"
adb_sleep 20
EOF
}
write_test_agent
cp "$FA_DIR/glassworks_loader.sh" "$T/boot/"
shutdown_trial() {
  # $1=sys.powerctl at signal time, $2=direct|dev|loader|int, $3=optional pre-start sys.powerctl, $4=expected rc (0|term)
  setp sys.powerctl "${3:-}"
  : > "$T/actions"
  : > "$T/kmsg"
  : > "$T/stopped"
  rm -f "$T/ready" "$T/root-owned/gw/bundle/bad-agent"
  GW_RUN="$T/root-owned/run" GW_ROOT="$T/root-owned/gw" GW_KMSG="$T/kmsg" GW_SH="$SH" SH="$SH" \
    GWA_MAGISK_BB="$T/bin/bb" GW_TEST_PCTL="$1" GW_EXPECT_RC="${4:-0}" python3 - "$2" <<'PY' || no "shutdown signal or time limit ($1/$2)"
import os, signal, subprocess, sys, time
t = os.environ["T"]
mode = sys.argv[1]
if mode in ("dev", "loader"):
    cmd = [os.environ["SH"], t+"/boot/glassworks_loader.sh", "run", "agent"]
else:
    cmd = [os.environ["SH"], t+"/bundle/services/agent.sh"]
p = subprocess.Popen(cmd, start_new_session=True)
try:
    for _ in range(250):
        if os.path.exists(t+"/ready"): break
        time.sleep(.01)
    else: raise RuntimeError("no agent")
    with open(t+"/props/sys.powerctl", "w") as f:
        f.write(os.environ["GW_TEST_PCTL"])
    if mode == "int":
        p.send_signal(signal.SIGINT)
    elif mode == "loader":
        os.killpg(p.pid, signal.SIGTERM)
    else:
        p.terminate()
    result = p.wait(timeout=2.8)
    exp = os.environ["GW_EXPECT_RC"]
    if exp == "term":
        assert result in (-signal.SIGTERM, 128 + signal.SIGTERM), f"got rc={result}"
    elif exp == "loader":
        assert result in (0, -signal.SIGTERM, 128 + signal.SIGTERM), f"got rc={result}"
    else:
        assert result == 0, f"got rc={result}"
finally:
    # Like init, reap all surviving children as soon as the service leader exits.
    try: os.killpg(p.pid, signal.SIGKILL)
    except ProcessLookupError: pass
    p.wait()
PY
}
reset_xl_procs() {
  rm -rf "$T/proc/391" "$T/proc/3951" "$T/proc/3952" "$T/proc/4001" "$T/proc/4002" "$T/proc/4003" "$T/proc/4004"
  # Exact XL panel rows: two root ppid=1 magiskd from /debug_ramdisk/magisk plus transient app_process64 child.
  mkproc 391 magiskd 1 0 /debug_ramdisk/magisk
  mkproc 3951 magiskd 1 0 /debug_ramdisk/magisk
  mkproc 3952 main 3951 0 /system/bin/app_process64
  # Foreign or disqualifying processes that must never be signaled.
  mkproc 4001 magiskd 1 0 /data/local/tmp/magisk
  mkproc 4002 magiskd 1 10050 /debug_ramdisk/magisk
  mkproc 4003 magiskd 391 0 /debug_ramdisk/magisk
  mkproc 4004 su 1 0 /debug_ramdisk/magisk
}
reset_xl_fs
reset_xl_mountinfo
reset_xl_procs
printf '/debug_ramdisk\n' > "$T/magisk.path"
printf '391 3951\n' > "$T/pids"
# Ordinary TERM on frames without their own trap re-raises default SIGTERM and skips loops_stop.
shutdown_trial "" direct "" term
eq "ordinary TERM leaves mounts and daemon alone" "$(cat "$T/actions")" ""
eq "ordinary TERM skips loops_stop on no-trap frames" "$(cat "$T/stopped")" ""
eq "ordinary TERM writes no shutdown kmsg line" "$(grep -c 'glassworks_agent: shutdown' "$T/kmsg" 2>/dev/null || true)" "0"
shutdown_trial reboot,userspace direct "" term
eq "userspace restart leaves mounts and daemon alone and exits via SIGTERM" "$(cat "$T/actions")" ""
eq "userspace restart writes no shutdown kmsg line" "$(grep -c 'glassworks_agent: shutdown' "$T/kmsg" 2>/dev/null || true)" "0"
# Latched sys.powerctl from before agent start must not trigger on a later ordinary restart.
shutdown_trial reboot,cancelled direct reboot,cancelled term
eq "latched sys.powerctl leaves mounts and daemon alone and exits via SIGTERM" "$(cat "$T/actions")" ""
eq "latched sys.powerctl writes no shutdown kmsg line" "$(grep -c 'glassworks_agent: shutdown' "$T/kmsg" 2>/dev/null || true)" "0"
expected_mounts=$(printf '%s\n' \
  '/product/overlay/GlassworksHotspotName/GlassworksHotspotName.apk' \
  '/product/overlay/GlassworksBootStrings/GlassworksBootStrings.apk' \
  '/odm/media/bootanimation.zip')
# SIGKILL confirmed magiskd first, then plain umount deepest first (no loops_stop on no-trap frames).
shutdown_trial reboot,adb direct
eq "XL two-magiskd fixture SIGKILLs both then plain-umounts all three owned binds deepest first" "$(cat "$T/actions")" "$(printf '%s\n' '-KILL 391' '-KILL 3951' "$expected_mounts")"
eq "shutdown skips loops_stop on no-trap frames" "$(cat "$T/stopped")" ""
kline=$(grep 'glassworks_agent: shutdown ' "$T/kmsg" | tail -1)
has "XL shutdown kmsg records killed=2 gone=2 plain=3 lazy=0" "$kline" "glassworks_agent: shutdown killed=2 gone=2 skipped=0 plain=3 lazy=0 elapsed_ms="
eq "shutdown kmsg contains no paths" "$(printf '%s\n' "$kline" | grep -c '/' || true)" "0"
# Real blocked-SIGTERM process (bounded by 10 s outer timeout so a regression never hangs).
/usr/bin/timeout -k 1 10 python3 - "$T/blocker.pid" <<'PY' &
import os, signal, sys, time
signal.signal(signal.SIGTERM, signal.SIG_IGN)
with open(sys.argv[1], "w") as f: f.write(str(os.getpid()))
while True: time.sleep(0.05)
PY
blocker_bg=$!
for _ in 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16 17 18 19 20; do [ -s "$T/blocker.pid" ] && break; sleep 0.05; done
bpid=$(cat "$T/blocker.pid")
kill -TERM "$bpid" 2>/dev/null; sleep 0.05; kill -0 "$bpid" 2>/dev/null || no "blocked-SIGTERM fixture died on SIGTERM"
mkproc "$bpid" magiskd 1 0 /debug_ramdisk/magisk
printf '%s\n' "$bpid" > "$T/pids"
touch "$T/real_kill"
shutdown_trial shutdown direct
# Check liveness before waiting so a regression fails immediately instead of hanging.
blocker_state=$(kill -0 "$bpid" 2>/dev/null && echo alive || echo gone)
kill -KILL "$bpid" 2>/dev/null || true
wait "$blocker_bg" 2>/dev/null || true
rm -f "$T/real_kill" "$T/blocker.pid"
eq "blocked-SIGTERM magiskd process is terminated by SIGKILL" "$blocker_state" "gone"
has "blocked-SIGTERM kmsg records killed=1 gone=1" "$(grep 'glassworks_agent: shutdown ' "$T/kmsg" | tail -1)" "killed=1 gone=1 skipped=0 plain=3 lazy=0 elapsed_ms="
reset_xl_procs
printf '391 4001 4002 4003 4004 3952\n' > "$T/pids"
shutdown_trial shutdown direct
eq "mixed candidates kill only confirmed magiskd and skip foreign processes" "$(cat "$T/actions")" "$(printf '%s\n' '-KILL 391' "$expected_mounts")"
has "mixed candidates kmsg records killed and skipped counts" "$(grep 'glassworks_agent: shutdown ' "$T/kmsg" | tail -1)" "killed=1 gone=1 skipped=5 plain=3 lazy=0 elapsed_ms="
reset_xl_procs
printf '4001 4002\n' > "$T/pids"
shutdown_trial shutdown direct
eq "unconfirmed daemons are skipped without blocking mount unmounts" "$(cat "$T/actions")" "$expected_mounts"
has "unconfirmed daemons kmsg records killed=0 skipped=2" "$(grep 'glassworks_agent: shutdown ' "$T/kmsg" | tail -1)" "killed=0 gone=0 skipped=2 plain=3 lazy=0 elapsed_ms="
: > "$T/pids"
shutdown_trial shutdown direct
eq "shutdown still handles owned binds without magiskd" "$(cat "$T/actions")" "$expected_mounts"
has "absent magiskd kmsg records killed=0 gone=0 skipped=0" "$(grep 'glassworks_agent: shutdown ' "$T/kmsg" | tail -1)" "killed=0 gone=0 skipped=0 plain=3 lazy=0 elapsed_ms="
reset_xl_procs
printf '391\n' > "$T/pids"
touch "$T/stay" "$T/tick_uptime"
: > "$T/ticks"
echo "100.50 0.00" > "$T/proc/uptime"
shutdown_trial shutdown direct
eq "lingering magiskd still proceeds to unmount owned binds" "$(cat "$T/actions")" "$(printf '%s\n' '-KILL 391' "$expected_mounts")"
has "lingering magiskd kmsg records killed=1 gone=0" "$(grep 'glassworks_agent: shutdown ' "$T/kmsg" | tail -1)" "killed=1 gone=0 skipped=0 plain=3 lazy=0 elapsed_ms="
eq "lingering magiskd wait stops at 500 ms uptime cap rather than 10 polls" "$(wc -l < "$T/ticks" | tr -d ' ')" "2"
rm -f "$T/stay" "$T/tick_uptime" "$T/ticks"
echo "100.50 0.00" > "$T/proc/uptime"
: > "$T/pids"
touch "$T/busy_first"
shutdown_trial shutdown direct
has "busy plain umount falls back to umount -l for that bind only" "$(grep 'glassworks_agent: shutdown ' "$T/kmsg" | tail -1)" "plain=2 lazy=1 elapsed_ms="
rm -f "$T/busy_first"
# Re-verify ownership right before lazy fallback: a mount stacked after plain failure is never detached.
reset_xl_mountinfo
touch "$T/stack_on_plain"
shutdown_trial shutdown direct
eq "mount stacked after plain umount failure is refused before lazy fallback" "$(cat "$T/actions")" "$(printf '%s\n' '/product/overlay/GlassworksHotspotName/GlassworksHotspotName.apk' '/product/overlay/GlassworksBootStrings/GlassworksBootStrings.apk' '/odm/media/bootanimation.zip')"
has "stacked-before-lazy kmsg records plain=2 lazy=0" "$(grep 'glassworks_agent: shutdown ' "$T/kmsg" | tail -1)" "plain=2 lazy=0 elapsed_ms="
rm -f "$T/stack_on_plain"
reset_xl_mountinfo
touch "$T/fail_first"
shutdown_trial shutdown direct
eq "a failing mount is skipped and the remaining owned binds still unmount" "$(cat "$T/actions")" "$(printf '%s\n' '/product/overlay/GlassworksHotspotName/GlassworksHotspotName.apk' '-l /product/overlay/GlassworksHotspotName/GlassworksHotspotName.apk' '/product/overlay/GlassworksBootStrings/GlassworksBootStrings.apk' '/odm/media/bootanimation.zip')"
has "failing mount kmsg records plain=2 lazy=0 umount_err=1" "$(grep 'glassworks_agent: shutdown ' "$T/kmsg" | tail -1)" "plain=2 lazy=0 umount_err=1 elapsed_ms="
rm -f "$T/fail_first"
touch "$T/hang"
shutdown_trial shutdown direct
has "a hanging unmount stays within the total shutdown limit" "$(cat "$T/actions")" "${expected_mounts%%$'\n'*}"
rm -f "$T/hang"

# Background subshell spawned after gw_announce_agent does not inherit TERM trap or run gw_shutdown.
reset_xl_fs; reset_xl_mountinfo; : > "$T/pids"; : > "$T/actions"; : > "$T/kmsg"
setp sys.powerctl ""
rm -f "$T/ready" "$T/sub_ready" "$T/sub_pid"
touch "$T/subshell_test"
GW_KMSG="$T/kmsg" GWA_MAGISK_BB="$T/bin/bb" "$SH" "$T/bundle/services/agent.sh" &
sub_parent=$!
for _ in 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16 17 18 19 20; do [ -f "$T/sub_ready" ] && [ -s "$T/sub_pid" ] && break; sleep 0.05; done
setp sys.powerctl shutdown
sub_child=$(cat "$T/sub_pid")
sub_sent=0
kill -TERM "$sub_child" 2>/dev/null && sub_sent=1
sub_gone=0
for _ in 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16 17 18 19 20; do
  if ! kill -0 "$sub_child" 2>/dev/null; then sub_gone=1; break; fi
  sleep 0.05
done
eq "background subshell receives TERM and exits" "$sub_sent:$sub_gone" "1:1"
eq "background subshell does not run gw_shutdown on TERM" "$(cat "$T/actions")" ""
eq "background subshell writes no shutdown kmsg on TERM" "$(grep -c 'glassworks_agent: shutdown' "$T/kmsg" 2>/dev/null || true)" "0"
kill -KILL "$sub_parent" "$sub_child" 2>/dev/null || true
wait "$sub_parent" 2>/dev/null || true
rm -f "$T/subshell_test" "$T/sub_ready" "$T/sub_pid"

# Boot-animation ownership: refuse dev zip and non-configured destinations; verify all frames match glassworks_frame.sh.
reset_xl_fs; : > "$T/pids"
mkfile "$T/data/glassworks/dev/bootanimation.zip"
mkfile "$T/fs/system/media/bootanimation.zip"
cat > "$T/proc/self/mountinfo" <<'EOF'
1 0 179:15 / /data rw - ext4 fake rw
2 0 179:15 /glassworks/dev/bootanimation.zip /odm/media/bootanimation.zip ro - ext4 fake ro
3 0 179:15 /glassworks/bundle/current/bootanimation.zip /system/media/bootanimation.zip ro - ext4 fake ro
EOF
shutdown_trial shutdown direct
eq "dev bootanimation and non-configured bootanimation destinations are refused" "$(cat "$T/actions")" ""
for fdir in "$FA_DIR"/../frames/*/tools/*; do
  [ -f "$fdir/glassworks_agent.sh" ] || continue
  froot="${fdir%/tools/*}/tools/root/glassworks_frame.sh"
  [ -f "$froot" ] || continue
  want_anim=$(sed -n 's/^ANIM_DEFAULT=//p' "$froot" | tail -1)
  have_anim=$(sed -n 's/^export ANIM_DST=//p' "$fdir/glassworks_agent.sh" | tail -1)
  eq "ANIM_DST matches ANIM_DEFAULT for ${fdir##*/frames/}" "$have_anim" "$want_anim"
done

# Negative safety-guard checks (removing any guard turns a check red).
# 1) Mount namespace mismatch
reset_xl_fs; reset_xl_mountinfo; reset_xl_procs; printf '391\n' > "$T/pids"
echo "mnt:[111]" > "$T/ns.self"; echo "mnt:[222]" > "$T/ns.init"
shutdown_trial shutdown direct
eq "mount namespace mismatch skips all unmounts and kills" "$(cat "$T/actions")" ""
has "mount namespace mismatch logs reason=ns" "$(grep 'glassworks_agent: shutdown ' "$T/kmsg" | tail -1)" "reason=ns"
rm -f "$T/ns.self" "$T/ns.init"
# 2) Target symlink, source symlink, wrong target device, non-overlay inode mismatch
reset_xl_fs; reset_xl_mountinfo; : > "$T/pids"
rm -f "$T/fs/product/overlay/GlassworksHotspotName/GlassworksHotspotName.apk"
ln -s /etc/hosts "$T/fs/product/overlay/GlassworksHotspotName/GlassworksHotspotName.apk"
rm -f "$T/data/adb/modules/glassworks_xl_overlays/system/product/overlay/GlassworksBootStrings/GlassworksBootStrings.apk"
ln -s /etc/hosts "$T/data/adb/modules/glassworks_xl_overlays/system/product/overlay/GlassworksBootStrings/GlassworksBootStrings.apk"
printf '%s 5:999\n' "$T/data/glassworks/bundle/current/bootanimation.zip" > "$T/stat.map"
shutdown_trial shutdown direct
eq "symlink targets, symlink sources, and mismatched non-overlay inodes are refused" "$(cat "$T/actions")" ""
reset_xl_fs; reset_xl_mountinfo
printf '%s 9:27\n' "$T/fs/odm/media/bootanimation.zip" "$T/fs/product/overlay/GlassworksHotspotName/GlassworksHotspotName.apk" "$T/fs/product/overlay/GlassworksBootStrings/GlassworksBootStrings.apk" > "$T/stat.map"
shutdown_trial shutdown direct
eq "targets resolving off /data device are refused" "$(cat "$T/actions")" ""

# 3) Replaced and //deleted overlays (ov_apply before restart) still detach cleanly.
reset_xl_fs; : > "$T/pids"
rm -f "$T/data/adb/modules/glassworks_xl_overlays/system/product/overlay/GlassworksBootStrings/GlassworksBootStrings.apk"
printf '%s 5:888\n' "$T/data/adb/modules/glassworks_xl_overlays/system/product/overlay/GlassworksHotspotName/GlassworksHotspotName.apk" > "$T/stat.map"
cat > "$T/proc/self/mountinfo" <<'EOF'
1 0 179:15 / /data rw - ext4 fake rw
2 0 179:15 /adb/modules/glassworks_xl_overlays/system/product/overlay/GlassworksBootStrings/GlassworksBootStrings.apk//deleted /product/overlay/GlassworksBootStrings/GlassworksBootStrings.apk ro - ext4 fake ro
3 0 179:15 /adb/modules/glassworks_xl_overlays/system/product/overlay/GlassworksHotspotName/GlassworksHotspotName.apk /product/overlay/GlassworksHotspotName/GlassworksHotspotName.apk ro - ext4 fake ro
EOF
shutdown_trial shutdown direct
eq "replaced and //deleted overlays after ov_apply still detach" "$(cat "$T/actions")" "$(printf '%s\n' '/product/overlay/GlassworksBootStrings/GlassworksBootStrings.apk' '/product/overlay/GlassworksHotspotName/GlassworksHotspotName.apk')"

# 4) Directory bind + child-mount guard
reset_xl_fs; : > "$T/pids"
mkdir -p "$T/data/adb/modules/glassworks_xl_overlays/system/product/overlay/GlassworksHotspotName" \
         "$T/fs/product/overlay/GlassworksHotspotName" \
         "$T/data/adb/modules/glassworks_xl_overlays/system/product/overlay/GlassworksBootStrings" \
         "$T/fs/product/overlay/GlassworksBootStrings"
cat > "$T/proc/self/mountinfo" <<'EOF'
1 0 179:15 / /data rw - ext4 fake rw
2 0 179:15 /adb/modules/glassworks_xl_overlays/system/product/overlay/GlassworksHotspotName /product/overlay/GlassworksHotspotName ro - ext4 fake ro
3 0 179:15 /adb/modules/glassworks_xl_overlays/system/product/overlay/GlassworksBootStrings /product/overlay/GlassworksBootStrings ro - ext4 fake ro
4 0 179:15 /other /product/overlay/GlassworksBootStrings/child ro - ext4 fake ro
EOF
shutdown_trial shutdown direct
eq "directory bind detaches while dir bind with child mount is skipped" "$(cat "$T/actions")" "/product/overlay/GlassworksHotspotName"

# 5) All 8 frame fixtures (including NSPanel Pro 120 and Dahua VTH5341G-W starting from /dev/glassworks_boot with OV_FLAT=1).
frame_fixture() {
  f_id=$1 f_boot=$2 f_mpath=$3 f_mod=$4 f_part=$5 f_entries=$6 f_flat=$7 f_src=$8 f_dst=$9
  rm -rf "$T/data" "$T/fs" "$T/stat.map" "$T/proc/501"
  mkdir -p "$T/data" "$T/fs"
  : > "$T/stat.map"
  mkfile "$T/data$f_src"; mkfile "$T/fs$f_dst"
  mkproc 501 magiskd 1 0 "$f_mpath/magisk"
  printf '%s\n' "$f_mpath" > "$T/magisk.path"
  printf '501\n' > "$T/pids"
  cat > "$T/proc/self/mountinfo" <<EOF
1 0 179:15 / /data rw - ext4 fake rw
2 0 179:15 $f_src $f_dst ro - ext4 fake ro
3 0 179:15 /adb/modules/glassworks_adbd_auth/system/bin/adbd /system/bin/adbd ro - ext4 fake ro
EOF
  GW_TEST_BOOT="$f_boot" GW_TEST_MOD="$f_mod" GW_TEST_PART="$f_part" GW_TEST_ENTRIES="$f_entries" GW_TEST_FLAT="$f_flat" \
    shutdown_trial shutdown direct
  eq "frame $f_id confirms magiskd ($f_mpath) and detaches own overlay only" "$(cat "$T/actions")" "$(printf '%s\n%s' '-KILL 501' "$f_dst")"
}
frame_fixture aqara-s1-plus /sbin /sbin s1kiosk_hotspot_name system/product/overlay "hotspot-name.apk:S1HotspotName" "" \
  /adb/modules/s1kiosk_hotspot_name/system/product/overlay/S1HotspotName/S1HotspotName.apk /product/overlay/S1HotspotName/S1HotspotName.apk
frame_fixture dahua-vth5341g /dev/glassworks_boot /sbin glassworks_dahua_overlays system/vendor/overlay "hotspot-name.apk:GlassworksHotspotName boot-strings.apk:GlassworksBootStrings" 1 \
  /adb/modules/glassworks_dahua_overlays/system/vendor/overlay/GlassworksHotspotName.apk /vendor/overlay/GlassworksHotspotName.apk
frame_fixture lululemon-mirror-1.1 /sbin /sbin glassworks_mirror11_overlays system/product/overlay "hotspot-name.apk:GlassworksHotspotName" "" \
  /adb/modules/glassworks_mirror11_overlays/system/product/overlay/GlassworksHotspotName/GlassworksHotspotName.apk /product/overlay/GlassworksHotspotName/GlassworksHotspotName.apk
frame_fixture shelly-wall-display-x1i /debug_ramdisk /debug_ramdisk glassworks_x1i_overlays system/product/overlay "hotspot-name.apk:GlassworksHotspotName boot-strings.apk:GlassworksBootStrings" "" \
  /adb/modules/glassworks_x1i_overlays/system/product/overlay/GlassworksHotspotName/GlassworksHotspotName.apk /product/overlay/GlassworksHotspotName/GlassworksHotspotName.apk
frame_fixture shelly-wall-display-x2i /debug_ramdisk /debug_ramdisk glassworks_x2i_overlays system/product/overlay "hotspot-name.apk:GlassworksHotspotName boot-strings.apk:GlassworksBootStrings" "" \
  /adb/modules/glassworks_x2i_overlays/system/product/overlay/GlassworksBootStrings/GlassworksBootStrings.apk /product/overlay/GlassworksBootStrings/GlassworksBootStrings.apk
frame_fixture shelly-wall-display-xl /debug_ramdisk /debug_ramdisk glassworks_xl_overlays system/product/overlay "hotspot-name.apk:GlassworksHotspotName boot-strings.apk:GlassworksBootStrings" "" \
  /adb/modules/glassworks_xl_overlays/system/product/overlay/GlassworksHotspotName/GlassworksHotspotName.apk /product/overlay/GlassworksHotspotName/GlassworksHotspotName.apk
frame_fixture sonoff-nspanel-pro-120 /dev/glassworks_boot /sbin glassworks_nspanel_overlays system/vendor/overlay "hotspot-name.apk:GlassworksHotspotName" 1 \
  /adb/modules/glassworks_nspanel_overlays/system/vendor/overlay/GlassworksHotspotName.apk /vendor/overlay/GlassworksHotspotName.apk
frame_fixture sonoff-nspanel-pro-gen2 /debug_ramdisk /debug_ramdisk glassworks_nspanel_gen2_overlays system/product/overlay "hotspot-name.apk:GlassworksHotspotName boot-strings.apk:GlassworksBootStrings" "" \
  /adb/modules/glassworks_nspanel_gen2_overlays/system/product/overlay/GlassworksHotspotName/GlassworksHotspotName.apk /product/overlay/GlassworksHotspotName/GlassworksHotspotName.apk
rm -rf "$T/proc/501"
printf '/debug_ramdisk\n' > "$T/magisk.path"
reset_xl_fs; reset_xl_mountinfo; : > "$T/pids"

# 6) NSPanel 120 & Gen 2: real trap lines keep zr_stop + loops_stop and run gw_shutdown only on shutdown TERM.
for model in 120 gen2; do
  agent="$FA_DIR/../frames/sonoff-nspanel-pro-$model/tools/root/glassworks_agent.sh"
  grep "^trap " "$agent" > "$T/nspanel_trap"
  shutdown_trial "" direct
  eq "NSPanel $model ordinary TERM stops radio and loops" "$(cat "$T/stopped")" "$(printf 'radio\nloops')"
  eq "NSPanel $model ordinary TERM leaves mounts alone" "$(cat "$T/actions")" ""
  shutdown_trial shutdown int
  eq "NSPanel $model INT stops radio and loops without gw_shutdown" "$(cat "$T/stopped")" "$(printf 'radio\nloops')"
  eq "NSPanel $model INT leaves mounts alone" "$(cat "$T/actions")" ""
  shutdown_trial shutdown direct
  eq "NSPanel $model shutdown TERM stops radio, loops and unmounts owned binds" "$(cat "$T/stopped")" "$(printf 'radio\nloops')"
  eq "NSPanel $model shutdown TERM unmounts owned binds" "$(cat "$T/actions")" "$expected_mounts"
done
# Dahua VTH5341G-W: real trap lines keep loops_stop and run gw_shutdown only on shutdown TERM.
grep "^trap " "$FA_DIR/../frames/dahua-vth5341g/tools/root/glassworks_agent.sh" > "$T/nspanel_trap"
shutdown_trial "" direct
eq "Dahua ordinary TERM stops loops" "$(cat "$T/stopped")" "loops"
eq "Dahua ordinary TERM leaves mounts alone" "$(cat "$T/actions")" ""
shutdown_trial shutdown int
eq "Dahua INT stops loops without gw_shutdown" "$(cat "$T/stopped")" "loops"
eq "Dahua INT leaves mounts alone" "$(cat "$T/actions")" ""
shutdown_trial shutdown direct
eq "Dahua shutdown TERM stops loops" "$(cat "$T/stopped")" "loops"
eq "Dahua shutdown TERM unmounts owned binds" "$(cat "$T/actions")" "$expected_mounts"
rm -f "$T/nspanel_trap"

# 7) S1 real fw_request and fw_init disable TERM during fw_do/fw_recover and restore gw_agent_term afterwards.
s1="$FA_DIR/../frames/aqara-s1-plus/tools/radio/glassworks_agent.sh"
awk '/^fw_request\(\)/,/^}/ { print } /^fw_init\(\)/,/^}/ { print }' "$s1" > "$T/s1_real_fns"
for s1_case in request recover; do
  rm -f "$T/flashed" "$T/recovered" "$T/ready_after" "$T/s1_run_recover"
  [ "$s1_case" = recover ] && touch "$T/s1_run_recover"
  shutdown_trial reboot direct "" term
  eq "S1 real $s1_case TERM terminates before flash completes" "$(test -e "$T/flashed" -o -e "$T/recovered" && echo ran || echo stopped)" "stopped"
  eq "S1 real $s1_case TERM leaves mounts alone" "$(cat "$T/actions")" ""
  eq "S1 real $s1_case TERM keeps in-progress recovery marker" "$(test -s "$T/s1fw/in-progress" && echo kept || echo gone)" "kept"
  # After real fw_request/fw_init returns normally, gw_agent_term must be restored (removing trap gw_agent_term TERM turns this red).
  rm -f "$T/flashed" "$T/recovered" "$T/ready" "$T/ready_after"
  setp sys.powerctl ""
  : > "$T/actions"
  GW_KMSG="$T/kmsg" GWA_MAGISK_BB="$T/bin/bb" "$SH" "$T/bundle/services/agent.sh" &
  s1_p=$!
  for _ in 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16 17 18 19 20; do [ -f "$T/ready_after" ] && break; sleep 0.05; done
  setp sys.powerctl shutdown
  kill -TERM "$s1_p" 2>/dev/null || true
  wait "$s1_p" 2>/dev/null || true
  eq "S1 real $s1_case restores gw_agent_term after returning" "$(cat "$T/actions")" "$expected_mounts"
done
rm -f "$T/s1_real_fns" "$T/s1_run_recover" "$T/flashed" "$T/recovered" "$T/ready_after"

# 8) Unchanged loader: dev/override runs directly on both dash & mksh; signed bundle survives group TERM under mksh.
mkdir -p "$T/root-owned/gw/dev"
cp "$T/bundle/services/agent.sh" "$T/root-owned/gw/dev/agent.sh"
: > "$T/root-owned/gw/dev/override"
reset_xl_fs; reset_xl_mountinfo; : > "$T/pids"
shutdown_trial shutdown dev
eq "dev/override runs directly and detaches owned mounts on TERM" "$(cat "$T/actions")" "$expected_mounts"
rm -rf "$T/root-owned/gw/dev"

if "$SH" -c 'test -n "$KSH_VERSION"'; then
  touch "$T/slow"
  shutdown_trial shutdown loader "" loader
  eq "unchanged mksh loader survives group TERM until all slow detaches finish" "$(cat "$T/actions")" "$expected_mounts"
  rm -f "$T/slow"
fi
rm -rf "$T"

echo "# $PASS passed, $FAIL failed"
[ "$FAIL" = 0 ]
