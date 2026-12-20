#!/system/bin/sh
# glassworks_bootwriter: rewrites an S1's own boot image over the air, in one of two modes (GWB_MODE):
#   loader  (#139, route 2; docs/research/s1-boot-writer.md) puts the frame loader into a 0.4.3 image. It ships in
#           the signed radio bundle (bootwriter/), and the bundle's radio helper (s1kiosk_radio.sh, root,
#           u:r:su:s0) starts it when this boot runs no loader. An app update from the update card and one from
#           Kiln over USB both bring that bundle, so both end here: there is no other path. When the bundle carries
#           the hybrid verifier and the keyring (bootwriter-files.sh), the loader it writes checks both signatures.
#   keys    (#1430, frames/aqara-s1-plus/research/loader-keys-upgrade.md) moves a loader image to hybrid signatures:
#           the hybrid verifier, the keyring and the loader that requires both, added to overlay.d with magiskboot
#           and every other byte left as it was. It ships in the signed frame bundle (bootwriter/), and the frame
#           agent (glassworks_agent.sh) starts it when this image has no keyring. First it checks the loaded
#           bundle's SLH-DSA signature (the app keeps it, files/frame/manifest.pqsig; today's loader never copies it)
#           with the new verifier, and puts it into that bundle before the write: without it, the new loader would
#           refuse the loaded bundle and run the boot copies.
#
# What it does, in order. Every check comes before the write; a failed check writes nothing.
#   1. Waits for the official Magisk APK (the app downloads it; rule 4: we never ship Magisk), takes it with
#      s1kiosk_verify --copy and checks the pinned SHA-256. Needs $NEED_KB free on /data.
#   2. Exports boot twice; the two must be byte-identical. The first is the backup, kept in $D for good.
#   3. Refuses an image it doesn't know: it must be one Magisk patched (magiskboot cpio test = 1) with our
#      0.4.3 services in it (loader), or with the frame loader and no keyring (keys). One already done is left alone.
#   4. loader: patches that same image with patch-ramdisk.sh, the FEL install's patch, under Magisk's busybox.
#      Carried over from the old image: the adb keys, the boot animation and a dev image's su service.
#      keys: adds the four files to its ramdisk (magiskboot cpio add) and repacks it. Refuses the result unless its
#      ramdisk is the old one plus exactly those three. Then puts the checked manifest.pqsig into the loaded bundle.
#   5. Refuses the result unless its kernel, dtb and header are the panel's own. Only overlay.d changes.
#   6. Writes boot, reads it back. A mismatch writes the backup back, reads that back, and stops: no restart.
#   7. Restarts once. glassworks_agent.sh, from the new image, checks the result after that restart.
# State: $D/state, one line, so a cut run (power, a helper restart) resumes from what it shows:
#   prepared <backup sha> <new sha> <bundle version>   checked and patched, not written yet
#   written|restarting <backup sha> <new sha> <bundle version> <radio mode>
#   restored|refused <bundle version> <why>            not tried again with this bundle
#   torn <backup sha> <new sha> <bundle version>       neither image read back: nothing more from here (FEL)
# For the app (Manage's Device page): $PUB/boot-writer, root 0644, first line "<state> <epoch> <detail>" as read by 1.1.x.
# Second line: GW_BW_<code> and zero or more space-separated arguments (paths/names without spaces or integers).
#   need-magisk | checking | refused | restored | restarting | installed | ok | error   (also the writer's log)
# Root only. Writes: $D, $PUB/boot-writer, and the boot partition (step 6 only).
MODE=${GWB_MODE:-loader}
D=${GWB_DIR:-/data/s1kiosk/radio/boot-writer}
FILES=${GWB_FILES:-${0%/*}}                   # this script's dir: the loader's files, patch-ramdisk.sh
BOOTFILES=${GWB_BOOTFILES:-/sbin}             # the running boot image's files (its verifier)
CUR=${GWB_CURRENT:-/data/glassworks/bundle/current}   # keys: the bundle the loader loaded this boot
APP_PQSIG=frame/manifest.pqsig                # keys: app -> writer, the loaded bundle's SLH-DSA signature
RADIOFILES=${GWB_RADIO:-${FILES%/*}}          # the radio bundle (otbr-agent, ot-ctl)
DEV=${GWB_BOOTDEV:-/dev/block/by-name/boot}
APP_DATA=${GWB_APP_DATA:-/data/data/sh.edm.s1kiosk}
PUB=${GWB_PUB:-/data/glassworks-pub}
DROP_CACHES=${GWB_DROP_CACHES:-/proc/sys/vm/drop_caches}
NEED_KB=${GWB_NEED_KB:-262144}                # 256 MiB: backup, a second export, the APK and the work dir
MAGISK_WAIT=${GWB_MAGISK_WAIT:-}              # seconds one run waits for the app's download; empty = as long as it takes
MAGISK_POLL=${GWB_MAGISK_POLL:-30}
BUNDLE_V=${GWB_BUNDLE_VERSION:-0}
APP_MAGISK=boot-writer/magisk.apk             # app -> writer, relative to the app's files/
MAGISK_SHA256=${GWB_MAGISK_SHA256:-89cefac0a318afa39fb3880c45c87b036c05bc1ebf02a7a715b7f8d7c26ac6e7}  # v31.1 = kiln/assets.lock.json
MAGISK_SIZE=${GWB_MAGISK_SIZE:-10679283}
ABI=armeabi-v7a
W=$D/work

say() { log -t glassworks_bootwriter "$*" 2>/dev/null; }
sha() { set -- $(sha256sum "$1" 2>/dev/null); echo "$1"; }
pub() { # state English code: the app-readable record, written whole (tmp + rename)
  mkdir -p "$PUB" && chown root:root "$PUB" && chmod 755 "$PUB" || return 0
  printf '%s %s %s\n%s\n' "$1" "$(date +%s)" "$2" "$3" > "$PUB/boot-writer.tmp" && chmod 644 "$PUB/boot-writer.tmp" &&
    mv -f "$PUB/boot-writer.tmp" "$PUB/boot-writer"
  setprop sys.s1kiosk.bootwriter.status "$1" 2>/dev/null
  say "$1: $2"
}
state_set() { echo "$*" > "$D/state.tmp" && chmod 600 "$D/state.tmp" && mv -f "$D/state.tmp" "$D/state" && sync; }
refuse() { state_set refused "$BUNDLE_V" "$1"; pub refused "$1" "$2"; rm -rf "$W"; exit 0; }
wait_() { pub "$1" "$2" "$3"; rm -rf "$W"; exit 0; }   # a condition that may clear: tried again at the next start
fail() { pub error "$1" "$2"; rm -rf "$W"; exit 1; }
part_size() { blockdev --getsize64 "$DEV" 2>/dev/null || stat -c %s "$DEV" 2>/dev/null; }
export_boot() { # dest: the whole partition
  dd if="$DEV" of="$1" bs=1048576 2>/dev/null && [ "$(stat -c %s "$1" 2>/dev/null)" = "$SIZE" ]
}
readback() { # the partition's SHA-256 as read from the device, not the page cache
  sync; echo 3 > "$DROP_CACHES" 2>/dev/null
  set -- $(dd if="$DEV" bs=1048576 2>/dev/null | sha256sum); echo "$1"
}
write_boot() { # image: the whole partition, flushed
  dd if="$1" of="$DEV" bs=1048576 conv=fsync 2>/dev/null && sync
}
mode_now() { if [ "$MODE" = keys ]; then getprop persist.glassworks.radio_mode; else getprop persist.s1kiosk.radio_mode; fi; }
restart() { # once: the state says so first, so a second start never restarts again
  set -- $(cat "$D/state")
  # Not recorded, no restart: the state stays "written", and the next start restarts from there
  state_set restarting "$2" "$3" "$4" "$5" || fail "cannot record the state before the restart: not restarting now" "GW_BW_RESTART_STATE"
  if [ "$MODE" = keys ]; then pub restarting "the hybrid verifier and keyring are written and checked; restarting once" "GW_BW_KEYS_RESTART"
  else pub restarting "the loader is written and checked; restarting once" "GW_BW_LOADER_RESTART"; fi
  ${GWB_REBOOT:-setprop sys.powerctl reboot,glassworks-loader}
  exit 0
}

case "$MODE" in
  loader) [ -n "$(getprop ro.glassworks.frame.id)" ] && exit 0      # this boot runs the loader: nothing to do here
          TAKE=$BOOTFILES/s1kiosk_verify ;;
  keys)   [ -n "$(getprop ro.glassworks.frame.id)" ] || exit 0      # only an image the loader runs from
          [ -e "$BOOTFILES/glassworks_bundle.keys" ] && exit 0       # this image checks both signatures already
          TAKE=$BOOTFILES/glassworks_verify ;;
  *) exit 2 ;;
esac
{ mkdir -p "$D" && chown root:root "$D" && chmod 700 "$D"; } || exit 1   # root only, whoever made it
# One writer at a time: every helper start starts one. A lock is its writer's "<boot id> <pid> <start time>": one from
# an earlier boot, or whose pid now belongs to another process (a reused pid), is stale and taken over.
ident() { # pid -> "<boot id> <pid> <start time in ticks>" (field 22 of /proc/<pid>/stat, counted after the comm)
  st_=$(cat "/proc/$1/stat" 2>/dev/null) || return 1
  st_=${st_##*) }; set -- "$1" $st_
  echo "$(cat /proc/sys/kernel/random/boot_id 2>/dev/null) $1 ${21:-}"
}
if ! mkdir "$D/run.lock" 2>/dev/null; then
  set -- $(cat "$D/run.lock/owner" 2>/dev/null)
  [ -n "${2:-}" ] && [ "$(ident "$2")" = "$*" ] && exit 0
  rm -rf "$D/run.lock"; mkdir "$D/run.lock" 2>/dev/null || exit 0
fi
ident $$ > "$D/run.lock/owner"; trap 'rm -rf "$D/run.lock"' EXIT
SIZE=$(part_size)
case "$SIZE" in ''|*[!0-9]*) fail "cannot read the size of $DEV" "GW_BW_SIZE $DEV" ;; esac

# --- what an earlier run left ----------------------------------------------------------------------------
set -- $(cat "$D/state" 2>/dev/null)
case "${1:-}" in
  restarting)
    # We restarted, and this boot still doesn't run what was written: never restart again; say what boot holds.
    if [ "$(readback)" = "$3" ]; then fail "boot holds the image written, but this boot didn't run it" "GW_BW_NOT_BOOTED"
    else fail "boot changed after the write: it no longer holds the image written" "GW_BW_BOOT_CHANGED"; fi ;;
  written)
    # Cut short around the write (power, a helper restart). Boot holds the new image: restart into it. Boot holds
    # the backup: the write never started, so start over. Anything else: stop.
    rb_=$(readback)
    if [ "$rb_" = "$3" ]; then restart
    elif [ "$rb_" != "$2" ]; then fail "boot is neither the backup nor the image written: not touching it" "GW_BW_UNEXPECTED_BOOT"; fi ;;
  torn)
    exit 0 ;;   # the error stays as it was said: recovery is FEL, never another write from here
  restored|refused)
    [ "$2" = "$BUNDLE_V" ] && exit 0 ;;   # this bundle tried already; a new bundle tries again
esac

# --- 1. space and the Magisk APK ---------------------------------------------------------------------------
free_=$(df -k "$D" 2>/dev/null | awk 'NR == 2 { print $4 }')
case "$free_" in ''|*[!0-9]*) wait_ checking "cannot read the free space on /data" "GW_BW_FREE_SPACE" ;; esac
[ "$free_" -ge "$NEED_KB" ] || wait_ waiting "not enough free space on /data: $((free_ / 1024)) MiB, needs $((NEED_KB / 1024)) MiB" "GW_BW_SPACE $((free_ / 1024)) $((NEED_KB / 1024))"
rm -rf "$W"
if ! mkdir -p "$W/x" "$W/p" || ! chmod 700 "$W"; then
  fail "cannot make $W" "GW_BW_MAKE_DIR $W"
fi
uid_=$(stat -c %u "$APP_DATA" 2>/dev/null)
case "$uid_" in ''|*[!0-9]*) fail "the app isn't installed" "GW_BW_NO_APP" ;; esac

# keys: the loaded bundle must pass the new verifier with the keyring, or the new loader would refuse it. Its
# SLH-DSA signature comes from the app (FrameInstaller keeps the one it staged), checked here before Magisk or boot.
if [ "$MODE" = keys ]; then
  for f in glassworks_loader.sh glassworks_frame.sh glassworks_bundle.keys glassworks_verify; do
    [ -s "$FILES/$f" ] || fail "the bundle has no $f" "GW_BW_MISSING_FILE $f"
  done
  [ -e "${CUR%/*}/next" ] && wait_ waiting "a frame update is staged for the next restart: the upgrade waits for it to load" "GW_BW_STAGED"
  { [ -d "$CUR" ] && [ ! -L "$CUR" ] && [ -f "$CUR/manifest" ] && [ -f "$CUR/manifest.sig" ]; } ||
    refuse "no loaded frame bundle: the upgrade comes with one" "GW_BW_NO_BUNDLE"
  if ! cp "$FILES/glassworks_verify" "$W/glassworks_verify" || ! chmod 700 "$W/glassworks_verify"; then
    fail "no space for the work dir" "GW_BW_WORK_SPACE"
  fi
  r_=0; "$TAKE" --copy "$APP_DATA" "files/$APP_PQSIG" "$uid_" max:16384 "$W/manifest.pqsig" >/dev/null 2>&1 || r_=$?
  case $r_ in
    0) ;;
    3) refuse "the app kept no post-quantum signature for the loaded frame bundle: the next frame update tries again" "GW_BW_NO_SIGNATURE" ;;
    *) refuse "the app's post-quantum signature can't be taken safely (verify --copy: $r_)" "GW_BW_COPY_SIGNATURE $r_" ;;
  esac
  "$W/glassworks_verify" --hybrid "$FILES/glassworks_bundle.keys" "$CUR/manifest" "$CUR/manifest.sig" "$W/manifest.pqsig" \
    >/dev/null 2>&1 || refuse "the loaded frame bundle doesn't pass the new verifier with the keyring: nothing written" "GW_BW_VERIFY_BUNDLE"
fi
# The app downloads it when the record says need-magisk (MagiskFetch); this run waits for it, holding the lock
# No deadline by default: a download that takes hours (a network outage) still lands in this run. A sleeping writer
# costs nothing, and a helper restart (which ends it) starts the next one.
end_=""; [ -n "$MAGISK_WAIT" ] && end_=$(( $(date +%s) + MAGISK_WAIT )); asked_=""
until "$TAKE" --copy "$APP_DATA" "files/$APP_MAGISK" "$uid_" "$MAGISK_SIZE" "$W/magisk.apk" >/dev/null 2>&1 &&
    [ "$(sha "$W/magisk.apk")" = "$MAGISK_SHA256" ]; do
  rm -f "$W/magisk.apk"
  [ -z "$end_" ] || [ "$(date +%s)" -lt "$end_" ] || wait_ need-magisk "waiting for the app to download the official Magisk APK" "GW_BW_DOWNLOAD"
  [ -n "$asked_" ] || { pub need-magisk "waiting for the app to download the official Magisk APK" "GW_BW_DOWNLOAD"; asked_=1; }
  sleep "$MAGISK_POLL"
done
( cd "$W/x" && unzip -o -q "$W/magisk.apk" assets/boot_patch.sh assets/util_functions.sh \
    "lib/$ABI/libmagiskboot.so" "lib/$ABI/libmagiskinit.so" "lib/$ABI/libmagisk.so" "lib/$ABI/libinit-ld.so" \
    "lib/$ABI/libbusybox.so" ) >/dev/null 2>&1 || fail "cannot unpack the Magisk APK" "GW_BW_UNPACK"
cp "$W/x/assets/boot_patch.sh" "$W/x/assets/util_functions.sh" "$W/p/" &&
  cp "$W/x/lib/$ABI/libmagiskboot.so" "$W/p/magiskboot" && cp "$W/x/lib/$ABI/libbusybox.so" "$W/p/busybox" &&
  cp "$W/x/lib/$ABI/libbusybox.so" "$W/p/magisk-busybox" && cp "$W/x/lib/$ABI/libmagiskinit.so" "$W/p/magiskinit" &&
  cp "$W/x/lib/$ABI/libmagisk.so" "$W/p/magisk" && cp "$W/x/lib/$ABI/libinit-ld.so" "$W/p/init-ld" ||
  fail "cannot unpack the Magisk APK" "GW_BW_UNPACK"
chmod 755 "$W/p/magiskboot" "$W/p/busybox"
MB=$W/p/magiskboot

# --- 2. two exports, the backup ----------------------------------------------------------------------------
pub checking "exporting boot twice" "GW_BW_EXPORT"
if ! export_boot "$W/export2.img" || ! export_boot "$W/export1.img"; then
  fail "cannot read $DEV" "GW_BW_READ $DEV"
fi
SHA=$(sha "$W/export1.img")
[ "$SHA" = "$(sha "$W/export2.img")" ] || refuse "two exports of boot differ: nothing written" "GW_BW_EXPORT_MISMATCH"
rm -f "$W/export2.img"
# One backup per panel: the image this panel ran before any write of ours. A run cut short after it was made
# finds it again (same bytes); boot that differs from it isn't ours to judge, so nothing is written.
if [ -f "$D/backup.img" ]; then
  [ "$(sha "$D/backup.img")" = "$SHA" ] || refuse "boot differs from the backup an earlier run kept: nothing written" "GW_BW_BACKUP_MISMATCH"
else
  cp "$W/export1.img" "$D/backup.img.tmp" && chmod 600 "$D/backup.img.tmp" && sync &&
    [ "$(sha "$D/backup.img.tmp")" = "$SHA" ] && mv -f "$D/backup.img.tmp" "$D/backup.img" ||
    { rm -f "$D/backup.img.tmp"; wait_ waiting "cannot write the backup to /data" "GW_BW_BACKUP_WRITE"; }
  echo "$SHA" > "$D/backup.sha256"
fi

# --- 3. an image this writer knows ------------------------------------------------------------------------
if ! mkdir -p "$W/cur" || ! cp "$W/export1.img" "$W/cur/boot.img"; then
  fail "no space for the work dir" "GW_BW_WORK_SPACE"
fi
( cd "$W/cur" && "$MB" unpack -h boot.img ) >/dev/null 2>&1 || refuse "boot is not an image Magisk's tools can read" "GW_BW_UNREADABLE"
st_=0; ( cd "$W/cur" && "$MB" cpio ramdisk.cpio test ) >/dev/null 2>&1 || st_=$?
has() { ( cd "$W/cur" && "$MB" cpio ramdisk.cpio "exists $1" ) >/dev/null 2>&1; }
# keys: the four files, as patch-boot-magisk.sh adds them to a fresh image (modes and paths). The frame config too: the
# shared loader reads it from the boot image and exits without it, and images made before the shared loader (every S1
# in the field) carry their settings inside their old loader instead (verified on the dev S1, 2026-12-03).
keys_add() { # <cpio file>, from the dir that holds the four files
  "$MB" cpio "$1" "add 0700 overlay.d/sbin/glassworks_verify glassworks_verify" \
    "add 0700 overlay.d/sbin/glassworks_loader.sh glassworks_loader.sh" \
    "add 0644 overlay.d/sbin/glassworks_frame.sh glassworks_frame.sh" \
    "add 0644 overlay.d/sbin/glassworks_bundle.keys glassworks_bundle.keys"
}
if [ "$MODE" = keys ]; then
  [ "$st_" = 1 ] || refuse "boot is not an image Magisk patched (cpio test $st_)" "GW_BW_NOT_PATCHED $st_"
  if has overlay.d/sbin/glassworks_bundle.keys; then
    pub installed "boot already checks both signatures" "GW_BW_KEYS_INSTALLED"; rm -rf "$W"; exit 0
  fi
  { has overlay.d/glassworks.rc && has overlay.d/sbin/glassworks_loader.sh && has overlay.d/sbin/glassworks_verify; } ||
    refuse "boot has no frame loader: not an image this upgrade knows" "GW_BW_NO_LOADER"
  # --- 4 (keys). Three files in, nothing else ------------------------------------------------------------
  mkdir -p "$W/k" && cp "$W/export1.img" "$W/k/boot.img" && cp "$W/glassworks_verify" "$W/k/" &&
    cp "$FILES/glassworks_loader.sh" "$FILES/glassworks_frame.sh" "$FILES/glassworks_bundle.keys" "$W/k/" || fail "no space for the work dir" "GW_BW_WORK_SPACE"
  pub checking "adding the hybrid verifier, the keyring and the loader to a copy of boot" "GW_BW_ADD_KEYS"
  ( cd "$W/k" && "$MB" unpack boot.img && keys_add ramdisk.cpio && "$MB" repack boot.img s1-boot.img ) > "$W/patch.log" 2>&1 ||
    { cp "$W/patch.log" "$D/patch.log"; refuse "the upgrade failed on this image (patch.log)" "GW_BW_UPGRADE_FAILED"; }
  cp "$W/patch.log" "$D/patch.log"
  NEW=$W/k/s1-boot.img
elif [ "$st_" = 1 ] && has overlay.d/glassworks.rc; then
  pub installed "boot already has the frame loader" "GW_BW_LOADER_INSTALLED"; rm -rf "$W"; exit 0
else
[ "$st_" = 1 ] || refuse "boot is not an image Magisk patched (cpio test $st_)" "GW_BW_NOT_PATCHED $st_"
has overlay.d/s1kiosk_radio.rc || refuse "boot is a Magisk image without the 0.4.3 services: not one this writer knows" "GW_BW_NO_SERVICES"

# --- 4. the patch: the FEL install's, on this same image ---------------------------------------------------
take() { ( cd "$W/cur" && "$MB" cpio ramdisk.cpio "extract $1 $W/p/$2" ) >/dev/null 2>&1; }
cp "$W/export1.img" "$W/p/boot.img" || fail "no space for the work dir" "GW_BW_WORK_SPACE"
for f in glassworks.rc glassworks_frame.sh glassworks_loader.sh glassworks_bundle.pub glassworks_agent_lib.sh \
    glassworks_agent.sh glassworks_firstboot.sh glassworks_netwatch.sh glassworks_update.sh patch-ramdisk.sh; do
  cp "$FILES/$f" "$W/p/" || fail "the bundle has no $f" "GW_BW_MISSING_FILE $f"
done
# The hybrid verifier and the keyring come together or not at all (bootwriter-files.sh): a keyring without the
# verifier that reads it would make the loader refuse every bundle.
HYBRID=""; [ -s "$FILES/glassworks_verify" ] && [ -s "$FILES/glassworks_bundle.keys" ] && HYBRID=1
if [ -n "$HYBRID" ]; then
  cp "$FILES/glassworks_verify" "$FILES/glassworks_bundle.keys" "$W/p/" || fail "no space for the work dir" "GW_BW_WORK_SPACE"
else
  cp "$BOOTFILES/s1kiosk_verify" "$W/p/glassworks_verify" || fail "no s1kiosk_verify in this boot image" "GW_BW_NO_VERIFIER"
fi
for b in otbr-agent ot-ctl; do cp "$RADIOFILES/$b" "$W/p/" || fail "the bundle has no $b" "GW_BW_MISSING_FILE $b"; done
take overlay.d/sbin/s1kiosk_adb_keys glassworks_adb_keys || : > "$W/p/glassworks_adb_keys"
{
  echo "0644 overlay.d/glassworks.rc glassworks.rc"
  echo "0644 overlay.d/sbin/glassworks_frame.sh glassworks_frame.sh"
  echo "0700 overlay.d/sbin/glassworks_loader.sh glassworks_loader.sh"
  echo "0700 overlay.d/sbin/glassworks_verify glassworks_verify"
  echo "0644 overlay.d/sbin/glassworks_bundle.pub glassworks_bundle.pub"
  [ -n "$HYBRID" ] && echo "0644 overlay.d/sbin/glassworks_bundle.keys glassworks_bundle.keys"
  echo "0600 overlay.d/sbin/glassworks_adb_keys glassworks_adb_keys"
  echo "0644 overlay.d/sbin/glassworks_agent_lib.sh glassworks_agent_lib.sh"
  echo "0700 overlay.d/sbin/glassworks_agent.sh glassworks_agent.sh"
  echo "0700 overlay.d/sbin/otbr-agent otbr-agent"
  echo "0700 overlay.d/sbin/ot-ctl ot-ctl"
  echo "0700 overlay.d/sbin/glassworks_firstboot.sh glassworks_firstboot.sh"
  echo "0700 overlay.d/sbin/glassworks_netwatch.sh glassworks_netwatch.sh"
  echo "0700 overlay.d/sbin/glassworks_update.sh glassworks_update.sh"
  echo "0700 overlay.d/sbin/magisk-busybox magisk-busybox"
  # the image's own boot animation (none: stock), and a dev image's su service, as they are
  take overlay.d/sbin/s1kiosk_bootanimation.zip glassworks_bootanimation.zip &&
    echo "0644 overlay.d/sbin/glassworks_bootanimation.zip glassworks_bootanimation.zip"
  take overlay.d/s1kiosk_devsu.rc s1kiosk_devsu.rc && take overlay.d/sbin/s1kiosk_devsu.sh s1kiosk_devsu.sh &&
    echo "0644 overlay.d/s1kiosk_devsu.rc s1kiosk_devsu.rc" && echo "0700 overlay.d/sbin/s1kiosk_devsu.sh s1kiosk_devsu.sh"
} > "$W/p/overlay.list"
pub checking "patching a copy of boot" "GW_BW_PATCH"
( cd "$W/p" && BOOTMODE=true ASH_STANDALONE=1 PREINITDEVICE=cache PATCH_SH="./busybox sh" ./busybox sh patch-ramdisk.sh ) \
  > "$W/patch.log" 2>&1 || { cp "$W/patch.log" "$D/patch.log"; refuse "the patch failed on this image (patch.log)" "GW_BW_PATCH_FAILED"; }
cp "$W/patch.log" "$D/patch.log"
NEW=$W/p/s1-boot.img
fi
[ "$(stat -c %s "$NEW" 2>/dev/null)" -le "$SIZE" ] 2>/dev/null || refuse "the patched image is larger than boot" "GW_BW_TOO_LARGE"
# padded to the partition with zeros, so the readback hash covers all of what is there afterwards
n_=$(( SIZE - $(stat -c %s "$NEW") ))
[ "$n_" = 0 ] || head -c "$n_" /dev/zero >> "$NEW"
[ "$(stat -c %s "$NEW")" = "$SIZE" ] || fail "cannot pad the patched image" "GW_BW_PAD"

# --- 5. same kernel, dtb and header ------------------------------------------------------------------------
mkdir -p "$W/new" && cp "$NEW" "$W/new/boot.img" && ( cd "$W/new" && "$MB" unpack -h boot.img ) >/dev/null 2>&1 ||
  refuse "the patched image can't be read back" "GW_BW_READ_PATCH"
for part in kernel dtb second extra kernel_dtb; do
  if [ -f "$W/cur/$part" ] || [ -f "$W/new/$part" ]; then
    [ "$(sha "$W/cur/$part")" = "$(sha "$W/new/$part")" ] || refuse "the patched image's $part differs from the panel's" "GW_BW_PART_CHANGED $part"
  fi
done
grep -v '^ramdisk' "$W/cur/header" > "$W/cur/header.cmp"; grep -v '^ramdisk' "$W/new/header" > "$W/new/header.cmp"
cmp -s "$W/cur/header.cmp" "$W/new/header.cmp" || refuse "the patched image's header (command line, version) differs" "GW_BW_HEADER_CHANGED"
if [ "$MODE" = keys ]; then
  # What repack wrote, unpacked again, must be the old ramdisk plus the four files, byte for byte
  { cp "$W/cur/ramdisk.cpio" "$W/k/expect.cpio" && ( cd "$W/k" && keys_add expect.cpio ) >/dev/null 2>&1 &&
    cmp -s "$W/k/expect.cpio" "$W/new/ramdisk.cpio"; } ||
    refuse "the upgraded image's ramdisk isn't the old one plus the four files" "GW_BW_RAMDISK_CHANGED"
  # The loaded bundle's SLH-DSA signature goes in first: once boot holds the new image, the new loader needs it
  { cp "$W/manifest.pqsig" "$CUR/manifest.pqsig.tmp" && chmod 600 "$CUR/manifest.pqsig.tmp" &&
    mv -f "$CUR/manifest.pqsig.tmp" "$CUR/manifest.pqsig" && sync; } ||
    { rm -f "$CUR/manifest.pqsig.tmp"; wait_ waiting "cannot put the post-quantum signature in the loaded bundle: nothing written" "GW_BW_STORE_SIGNATURE"; }
else
  ( cd "$W/new" && "$MB" cpio ramdisk.cpio "exists overlay.d/glassworks.rc" && ! "$MB" cpio ramdisk.cpio "exists overlay.d/s1kiosk_radio.rc" ) \
    >/dev/null 2>&1 || refuse "the patched image doesn't hold the loader in place of the 0.4.3 services" "GW_BW_MISSING_PATCH"
fi
NSHA=$(sha "$NEW")
MODE0=$(mode_now)
state_set prepared "$SHA" "$NSHA" "$BUNDLE_V" || wait_ waiting "cannot record the state on /data: nothing written" "GW_BW_SAVE_STATE"

# --- 6. the write ------------------------------------------------------------------------------------------
# init kills a service's whole process group, by cgroup, when it restarts it (any app may ask, SELinux being
# permissive). Out of that group, a helper restart during the write can't cut it short. Best effort.
[ -w /acct/cgroup.procs ] && echo $$ > /acct/cgroup.procs 2>/dev/null
pub checking "writing boot" "GW_BW_WRITE"
# Recorded before the write, or no write: a cut write must find "written" at the next start
state_set written "$SHA" "$NSHA" "$BUNDLE_V" "${MODE0:--}" || wait_ waiting "cannot record the state on /data: nothing written" "GW_BW_SAVE_STATE"
if ! write_boot "$NEW"; then got_=""; else got_=$(readback); fi
# Root-made test switch for the panel run (docs/research/s1-boot-writer.md): treat this readback as a mismatch
if [ -f "$D/force-readback-mismatch" ] && [ ! -L "$D/force-readback-mismatch" ] &&
   [ "$(stat -c %u "$D/force-readback-mismatch")" = 0 ]; then
  rm -f "$D/force-readback-mismatch"; say "forced readback mismatch (test switch)"; got_=forced
fi
if [ "$got_" != "$NSHA" ]; then
  state_set prepared "$SHA" "$NSHA" "$BUNDLE_V"   # boot isn't known good: never restart into it
  say "readback ${got_:-failed}, wanted $NSHA: writing the backup back"
  write_boot "$D/backup.img"
  if [ "$(readback)" = "$SHA" ]; then
    state_set restored "$BUNDLE_V" "readback mismatch"
    pub restored "boot read back wrong after the write; the backup is back and checked; no restart" "GW_BW_RESTORED"
    rm -rf "$W"; exit 1
  fi
  state_set torn "$SHA" "$NSHA" "$BUNDLE_V"
  pub error "boot read back wrong, and so did the backup written back: do not restart; recover with FEL" "GW_BW_RECOVER"
  exit 1
fi
rm -rf "$W"

# --- 7. once -----------------------------------------------------------------------------------------------
restart
