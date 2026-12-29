# Runs ON the panel, sent by recon.sh / recon.ps1 as `adb shell sh` on stdin. Read-only: no writes, no setprop.
exec 2>&1
for p in \
  ro.product.model ro.product.device ro.product.name ro.product.brand ro.product.board \
  ro.product.version ro.product.manufacturer ro.board.platform ro.hardware ro.hardware.egl \
  ro.hardware.vulkan ro.build.fingerprint ro.build.display.id ro.build.type ro.build.tags \
  ro.debuggable ro.secure ro.adb.secure service.adb.tcp.port persist.adb.tcp.port service.adb.root \
  ro.build.version.release ro.build.version.sdk ro.build.version.security_patch \
  ro.product.cpu.abi ro.product.cpu.abilist ro.product.cpu.abilist32 ro.product.cpu.abilist64 \
  ro.boot.verifiedbootstate ro.boot.flash.locked ro.boot.veritymode ro.boot.vbmeta.device_state \
  ro.boot.vbmeta.avb_version ro.boot.oem_unlocked ro.oem_unlock_supported \
  ro.boot.slot_suffix ro.boot.dynamic_partitions ro.treble.enabled ro.build.system_root_image \
  ro.boot.mode ro.bootmode ro.sf.lcd_density ro.sf.hwrotation \
  ro.surface_flinger.primary_display_orientation persist.sys.timezone ro.zygote; do
  printf "%-44s = %s\n" "$p" "$(getprop "$p")"
done
echo "--- id / getenforce / uname ---"
id
getenforce
uname -a
echo "--- device-tree model / compatible ---"
tr '\0' ' ' < /proc/device-tree/model 2>/dev/null; echo
tr '\0' '\n' < /proc/device-tree/compatible 2>/dev/null || true
echo "--- su probe (presence only, never executed) ---"
ls -la /system/bin/su /system/xbin/su /sbin/su /debug_ramdisk/su 2>/dev/null || echo "no su binary found"
echo "--- display ---"
wm size
wm density
dumpsys display | grep -E "mBaseDisplayInfo|PhysicalDisplayInfo|orientation" | head -n 10
echo "--- battery ---"
dumpsys battery
