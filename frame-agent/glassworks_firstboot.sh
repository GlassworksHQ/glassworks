#!/system/bin/sh
# glassworks_firstboot: shared Glassworks first-boot provisioning (frame-agent/README.md). Runs as root from
# the boot image (the glassworks_firstboot slot in glassworks.rc), once per panel: a marker in /data/glassworks
# stops it from undoing a later user choice.
#
# The installer may bake the installing computer's adb public key into the boot image
# (overlay.d/sbin/glassworks_adb_keys); this authorizes that key and enables adb over USB, so the install can
# continue with no screen interaction. Frame-specific knobs (from glassworks_frame.sh / services/frame.sh):
#   PKG                    kiosk package id (used with FIRSTBOOT_REAUTH_ADB=1 to detect pre-app boots)
#   FIRSTBOOT_OLD_MARK     optional legacy marker path (if present, provisioning already ran and exits 0)
#   FIRSTBOOT_REAUTH_ADB   1: re-authorize ADB keys and enable USB ADB when the boot image carries a new key or
#                          the kiosk app is not installed yet (e.g. re-install after Undo); 0 (default): once
#   FIRSTBOOT_REPLACE_MTP  1: replace plain mtp in persist.sys.usb.config with adb; 0 (default): append adb (mtp,adb)
#   FIRSTBOOT_USB_BOUNCE   1: if sys.usb.config still omits adb after adb_enabled=1, bounce through none -> persist
#   frame_firstboot_pre_adb()  optional hook called before enabling ADB when the kiosk app is not installed yet
BOOT=${GW_BOOT:-${0%/*}}
MARK=${GWF_ROOT:-/data/glassworks}/.firstboot-done
ADB_MARK=${GWF_ROOT:-/data/glassworks}/.firstboot-adb-key
KEYS=$BOOT/glassworks_adb_keys   # the boot image's, also when this script comes from a bundle
ADB_KEYS=${GWF_ADB_KEYS:-/data/misc/adb/adb_keys}
log() { echo "glassworks_firstboot: $*" > "${GWF_KMSG:-/dev/kmsg}" 2>/dev/null; }

PKG=""
FIRSTBOOT_OLD_MARK=""
FIRSTBOOT_REAUTH_ADB=0
FIRSTBOOT_REPLACE_MTP=0
FIRSTBOOT_USB_BOUNCE=0
if [ -n "${GW_FRAME_CONF:-}" ] && [ -f "$GW_FRAME_CONF" ]; then
  # shellcheck disable=SC1090
  . "$GW_FRAME_CONF"
elif [ -n "${GW_DEV:-}" ] && [ -f "${0%/*}/glassworks_frame.sh" ]; then
  # shellcheck disable=SC1090
  . "${0%/*}/glassworks_frame.sh"
elif [ -n "${GW_BUNDLE:-}" ] && [ -f "$GW_BUNDLE/services/frame.sh" ]; then
  # shellcheck disable=SC1090
  . "$GW_BUNDLE/services/frame.sh"
elif [ -f "$BOOT/glassworks_frame.sh" ]; then
  # shellcheck disable=SC1090
  . "$BOOT/glassworks_frame.sh"
fi

[ -n "$FIRSTBOOT_OLD_MARK" ] && [ -e "$FIRSTBOOT_OLD_MARK" ] && exit 0
if [ "$FIRSTBOOT_REAUTH_ADB" != 1 ] && [ -e "$MARK" ]; then exit 0; fi

mkdir -p "${MARK%/*}" && chown root:root "${MARK%/*}" && chmod 700 "${MARK%/*}"

if [ -s "$KEYS" ]; then
  do_adb=0
  key_hash=""
  app_missing=""
  if [ "$FIRSTBOOT_REAUTH_ADB" = 1 ]; then
    set -- $(sha256sum "$KEYS" 2>/dev/null)
    key_hash=$1
    prev_hash=""
    [ -f "$ADB_MARK" ] && read -r prev_hash < "$ADB_MARK" 2>/dev/null
    if [ -n "$PKG" ]; then pm path "$PKG" >/dev/null 2>&1 || app_missing=1; fi
    if [ ! -e "$MARK" ] || [ -n "$app_missing" ] || [ "$key_hash" != "$prev_hash" ]; then do_adb=1; fi
  else
    do_adb=1
    if command -v frame_firstboot_pre_adb >/dev/null 2>&1; then
      if [ -z "$PKG" ] || ! pm path "$PKG" >/dev/null 2>&1; then app_missing=1; fi
    fi
  fi
  if [ "$do_adb" = 1 ]; then
    adb_dir=${ADB_KEYS%/*}
    mkdir -p "$adb_dir"
    chown system:shell "$adb_dir" 2>/dev/null || chown 1000:2000 "$adb_dir" 2>/dev/null
    chmod 2750 "$adb_dir" 2>/dev/null; restorecon "$adb_dir" 2>/dev/null
    [ -e "$ADB_KEYS" ] || : > "$ADB_KEYS"
    n=0
    while IFS= read -r k || [ -n "$k" ]; do
      [ -n "$k" ] || continue
      grep -qxF "$k" "$ADB_KEYS" || { echo "$k" >> "$ADB_KEYS"; n=$((n + 1)); }
    done < "$KEYS"
    chown system:shell "$ADB_KEYS" 2>/dev/null || chown 1000:2000 "$ADB_KEYS" 2>/dev/null
    chmod 0640 "$ADB_KEYS" 2>/dev/null; restorecon "$ADB_KEYS" 2>/dev/null
    if [ -n "$app_missing" ] && command -v frame_firstboot_pre_adb >/dev/null 2>&1; then
      frame_firstboot_pre_adb
    fi
    cfg=$(getprop persist.sys.usb.config)
    case ",$cfg," in
      *,adb,*) ;;
      ,,|,none,) setprop persist.sys.usb.config adb ;;
      ,mtp,)
        if [ "$FIRSTBOOT_REPLACE_MTP" = 1 ]; then setprop persist.sys.usb.config adb
        else setprop persist.sys.usb.config "$cfg,adb"; fi ;;
      *) setprop persist.sys.usb.config "$cfg,adb" ;;
    esac
    settings put global adb_enabled 1
    if [ "$FIRSTBOOT_USB_BOUNCE" = 1 ]; then
      sleep 1
      # If adb_enabled was already 1 (or stock ro.adb.secure=1 flipped USB to mtp during boot), bounce configfs through none -> adb.
      case ",$(getprop sys.usb.config)," in
        *,adb,*) ;;
        *) setprop sys.usb.config none; sleep 1; setprop sys.usb.config "$(getprop persist.sys.usb.config)" ;;
      esac
    fi
    if [ "$FIRSTBOOT_REAUTH_ADB" = 1 ] && [ -n "$key_hash" ]; then
      echo "$key_hash" > "$ADB_MARK" && chmod 600 "$ADB_MARK"
    fi
    log "authorized $n new adb key(s); usb config $(getprop sys.usb.config) (persist $(getprop persist.sys.usb.config))"
  fi
elif [ ! -e "$MARK" ]; then
  log "no installer adb key in the boot image; adb left as is"
fi

[ -e "$MARK" ] && exit 0
# A factory-reset panel may boot with Wi-Fi off, and Android won't let the app (targetSdk > 28) turn it on, so Improv
# (over Bluetooth or from the installer) and "Choose network" couldn't join.
# Turn it on once here; the user can still switch it off later.
if [ "$(settings get global wifi_on)" != 1 ]; then svc wifi enable && log "Wi-Fi turned on"; fi
touch "$MARK"
