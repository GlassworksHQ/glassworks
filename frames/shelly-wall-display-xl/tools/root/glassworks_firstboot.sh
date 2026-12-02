#!/system/bin/sh
# Glassworks first-boot provisioning on the Shelly Wall Display XL: the S1's (frames/aqara-s1-plus/tools/root), less
# the S1's old marker. Runs as root from the boot image (the glassworks_firstboot slot in glassworks.rc), once per
# panel: a marker in /data/glassworks stops it from undoing a later user choice.
#
# The installer may bake the installing computer's adb public key into the boot image
# (overlay.d/sbin/glassworks_adb_keys); this authorizes that key and keeps adb over USB on, so the install can continue
# with no screen interaction.
MARK=${GWF_ROOT:-/data/glassworks}/.firstboot-done
ADB_MARK=${GWF_ROOT:-/data/glassworks}/.firstboot-adb-key
KEYS=${GW_BOOT:-${0%/*}}/glassworks_adb_keys   # the boot image's, also when this script comes from a bundle
ADB_KEYS=/data/misc/adb/adb_keys
PKG=dev.glassworks.shelly_xl
log() { echo "glassworks_firstboot: $*" > /dev/kmsg; }

mkdir -p "${MARK%/*}" && chown root:root "${MARK%/*}" && chmod 700 "${MARK%/*}"

# Authorize the installer's ADB key and ensure USB ADB is enabled whenever:
#  - this is the first boot, OR
#  - the boot image carries a new installer key (re-flash from another browser/computer), OR
#  - Glassworks is not installed yet (e.g. re-install after Undo, where .firstboot-done stayed on /data).
# Once Glassworks is installed and this key has been provisioned, subsequent boots leave adb_enabled alone so
# user choices (disabling USB debugging or revoking the installer key) stick.
if [ -s "$KEYS" ]; then
  set -- $(sha256sum "$KEYS" 2>/dev/null)
  key_hash=$1
  prev_hash=""
  [ -f "$ADB_MARK" ] && read -r prev_hash < "$ADB_MARK" 2>/dev/null
  app_missing=""
  pm path "$PKG" >/dev/null 2>&1 || app_missing=1
  if [ ! -e "$MARK" ] || [ -n "$app_missing" ] || [ "$key_hash" != "$prev_hash" ]; then
    mkdir -p /data/misc/adb
    [ -e "$ADB_KEYS" ] || : > "$ADB_KEYS"
    n=0
    while IFS= read -r k || [ -n "$k" ]; do
      [ -n "$k" ] || continue
      grep -qxF "$k" "$ADB_KEYS" || { echo "$k" >> "$ADB_KEYS"; n=$((n + 1)); }
    done < "$KEYS"
    chown system:shell "$ADB_KEYS"; chmod 0640 "$ADB_KEYS"; restorecon "$ADB_KEYS" 2>/dev/null
    # Shelly's stock launcher (cloud.shelly.stargate) calls Settings.Global.putInt("adb_enabled", 0) on
    # startup unless its debug flag is on, tearing down USB ADB (switching to MTP 2207:0007) right as Kiln
    # connects. Disable and stop it here before enabling ADB while Glassworks is not yet installed; Kiln's
    # provision step disables it anyway, and Undo re-enables it.
    if [ -n "$app_missing" ]; then
      pm disable-user --user 0 cloud.shelly.stargate >/dev/null 2>&1
      am force-stop cloud.shelly.stargate >/dev/null 2>&1
    fi
    cfg=$(getprop persist.sys.usb.config)
    case ",$cfg," in
      *,adb,*) ;;
      ,,|,none,|,mtp,) setprop persist.sys.usb.config adb ;;
      *) setprop persist.sys.usb.config "$cfg,adb" ;;
    esac
    settings put global adb_enabled 1
    sleep 1
    # If adb_enabled was already 1 (or stock ro.adb.secure=1 flipped USB to mtp during boot), bounce configfs through none -> adb.
    case ",$(getprop sys.usb.config)," in
      *,adb,*) ;;
      *) setprop sys.usb.config none; sleep 1; setprop sys.usb.config "$(getprop persist.sys.usb.config)" ;;
    esac
    [ -n "$key_hash" ] && { echo "$key_hash" > "$ADB_MARK"; chmod 600 "$ADB_MARK"; }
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
