# shellcheck shell=sh disable=SC2034
# Frame configuration and hooks for Dahua VTH5341G-W (Rockchip PX30, Android 8.1), sourced by frame-agent scripts.
FRAME_ID=dahua-vth5341g
BOOT_FRAME_VERSION=1.0.1
PKG=dev.glassworks.dahua_vth5341g
ACTIVITY=$PKG/dev.glassworks.dahuavth.Launcher
ANIM_DEFAULT=/system/media/bootanimation.zip
LONG_SLOTS="agent"
ONESHOT_SLOTS="firstboot update"
# Stock VTH5341G-W sets ro.adb.secure=0: seed Kiln's authorized key and enforce ro.adb.secure=1 at boot.
LOADER_ADB_SECURE=1
FIRSTBOOT_REAUTH_ADB=1
FIRSTBOOT_REPLACE_MTP=1
FIRSTBOOT_USB_BOUNCE=1

DAHUA_DEBLOAT_MOD=${GW_DAHUA_DEBLOAT_MOD:-/data/adb/modules/glassworks_dahua_debloat}
DAHUA_SYS_ROOT=${GW_SYS_ROOT:-/sys}
DAHUA_GPIO_ROOT=${GW_GPIO_ROOT:-$DAHUA_SYS_ROOT/class/gpio}
DAHUA_IIO_TAMPER=${GW_IIO_TAMPER:-$DAHUA_SYS_ROOT/bus/iio/devices/iio:device0/in_voltage1_raw}
DAHUA_APP_DIRS="DHPalBridge LamyDvrServer LamyExNetwork LamyProxyServer"
DAHUA_PRIV_APP_DIRS="Alarm AndroidMonitor DHFactoryTest DHRpcServer HomeLauncher Infomation LamyAlarmServer LamyAudioServer LamyConfigManager LamyCoreServer LamyEncoderProxy LamyEthernet LamyLogServer LamyTalkServer LamyUserManagerService ProjectSettings VTHProvisionN VideoIntercom"
DAHUA_OUTPUT_GPIOS="13 17"
DAHUA_INPUT_GPIOS="99 101 103 104 105 108 110 111"

dahua_install_debloat_module() {
  if [ ! -f "$DAHUA_DEBLOAT_MOD/module.prop" ]; then
    mkdir -p "$DAHUA_DEBLOAT_MOD" 2>/dev/null || return 0
    cat <<'EOF' > "$DAHUA_DEBLOAT_MOD/module.prop"
id=glassworks_dahua_debloat
name=Glassworks Dahua Debloat
version=1.0.0
versionCode=1
author=Glassworks
description=Masks persistent stock Dahua/VTH/Lamy system apps in RAM without modifying /system
EOF
    for d in $DAHUA_APP_DIRS; do
      mkdir -p "$DAHUA_DEBLOAT_MOD/system/app/$d" 2>/dev/null || true
      : > "$DAHUA_DEBLOAT_MOD/system/app/$d/.replace" 2>/dev/null || true
    done
    for d in $DAHUA_PRIV_APP_DIRS; do
      mkdir -p "$DAHUA_DEBLOAT_MOD/system/priv-app/$d" 2>/dev/null || true
      : > "$DAHUA_DEBLOAT_MOD/system/priv-app/$d/.replace" 2>/dev/null || true
    done
  fi
  if [ ! -f "$DAHUA_DEBLOAT_MOD/system.prop" ]; then
    mkdir -p "$DAHUA_DEBLOAT_MOD" 2>/dev/null || return 0
    # Stock Dahua sets tiny ART heap bounds (16m start / 512k minfree / 8m maxfree / 0.75 util); with ~1.1 GB freed
    # by debloat on this 2 GB panel, sizing the heap appropriately halves cold-start GCs and trims scroll pauses.
    cat <<'EOF' > "$DAHUA_DEBLOAT_MOD/system.prop"
dalvik.vm.heapstartsize=32m
dalvik.vm.heapminfree=8m
dalvik.vm.heapmaxfree=32m
dalvik.vm.heaptargetutilization=0.5
dalvik.vm.heapgrowthlimit=256m
EOF
    chmod 0644 "$DAHUA_DEBLOAT_MOD/system.prop" 2>/dev/null || true
  fi
}

dahua_clean_shutdown() {
  # Stop magiskd and lazy-unmount userdata-backed Magisk bind-mounts under /system, /vendor, /oem so /data and
  # /cache unmount cleanly on reboot without hanging or triggering next-boot fsck.
  killall magiskd 2>/dev/null || pkill -x magiskd 2>/dev/null || true
  _mounts=${GW_MOUNTS:-/proc/mounts}
  [ -r "$_mounts" ] || return 0
  _dev=$(while read -r d_ m_ _rest; do [ "$m_" = "/data" ] && { echo "$d_"; break; }; done < "$_mounts")
  [ -n "$_dev" ] || return 0
  _targets=""
  while read -r d_ m_ _rest; do
    [ "$d_" = "$_dev" ] || continue
    case "$m_" in
      /system/*|/vendor/*|/oem/*|/product/*|/odm/*) _targets="$m_
$_targets" ;;
    esac
  done < "$_mounts"
  printf '%s' "$_targets" | while IFS= read -r t_; do
    [ -n "$t_" ] && umount -l "$t_" 2>/dev/null || true
  done
}

dahua_app_uid() {
  _ad=${GWA_APP_DATA:-/data/data/$PKG}
  [ -d "$_ad" ] || return 1
  _u=$(stat -c %u "$_ad" 2>/dev/null) || return 1
  case "$_u" in ''|*[!0-9]*) return 1 ;; esac
  [ "$_u" -ge 10000 ] || return 1
  echo "$_u"
}

dahua_chown_outputs() {
  _uid=$(dahua_app_uid) || _uid=""
  for g in $DAHUA_OUTPUT_GPIOS; do
    _v="$DAHUA_GPIO_ROOT/gpio$g/value"
    [ -e "$_v" ] || continue
    if [ -n "$_uid" ]; then
      chown "$_uid:$_uid" "$_v" 2>/dev/null || true
    fi
    chmod 0600 "$_v" 2>/dev/null || true
  done
}

dahua_export_gpios() {
  # Unload Dahua's lamydriver.ko so all 10 wired I/O pins are owned by standard Linux /sys/class/gpio. It leaves its
  # suspend notifier registered, and the kernel panics calling it when the panel next suspends (screen off, app
  # stopped by an update), so a kernel wake lock keeps this mains-powered panel from ever suspending. Taken first.
  _dahua_sys_write glassworks_frame "$DAHUA_SYS_ROOT/power/wake_lock"
  grep -qw glassworks_frame "$DAHUA_SYS_ROOT/power/wake_lock" 2>/dev/null ||
    log -t glassworks_frame "no kernel wake lock: a suspend would restart the panel" 2>/dev/null || true
  rmmod lamydriver 2>/dev/null || true
  for g in $DAHUA_OUTPUT_GPIOS; do
    [ -d "$DAHUA_GPIO_ROOT/gpio$g" ] || echo "$g" > "$DAHUA_GPIO_ROOT/export" 2>/dev/null || true
    if [ -d "$DAHUA_GPIO_ROOT/gpio$g" ]; then
      # Skip writing 'out' when already configured as output: sysfs resets an output low on direction writes.
      [ "$(cat "$DAHUA_GPIO_ROOT/gpio$g/direction" 2>/dev/null)" = out ] || echo out > "$DAHUA_GPIO_ROOT/gpio$g/direction" 2>/dev/null || true
    fi
  done
  dahua_chown_outputs
  for g in $DAHUA_INPUT_GPIOS; do
    [ -d "$DAHUA_GPIO_ROOT/gpio$g" ] || echo "$g" > "$DAHUA_GPIO_ROOT/export" 2>/dev/null || true
    if [ -d "$DAHUA_GPIO_ROOT/gpio$g" ]; then
      [ "$(cat "$DAHUA_GPIO_ROOT/gpio$g/direction" 2>/dev/null)" = in ] || echo in > "$DAHUA_GPIO_ROOT/gpio$g/direction" 2>/dev/null || true
      chmod 0444 "$DAHUA_GPIO_ROOT/gpio$g/value" 2>/dev/null || true
    fi
  done
  chmod 0444 "$DAHUA_IIO_TAMPER" 2>/dev/null || true
}

_dahua_sys_write() {
  [ -w "$2" ] && printf '%s\n' "$1" > "$2" 2>/dev/null || true
}

dahua_tune_perf() {
  # Mains-powered wall panel tuning verified on PX30 (idle ~51-52 C vs 53.8 C stock, 70 C passive trip):
  # - Stock dmc_ondemand stays pinned at 528 MHz (0 transitions ever); performance unlocks 666 MHz (+26% DRAM BW).
  # - Stock Mali-G31 sits at 200 MHz 98.6% of uptime with 100 ms polling; raise floor to 300 MHz, 20 ms poll, coarse_demand.
  # - Tighten CPU interactive ramp + extend touch boostpulse (40 ms -> 500 ms) while still idling down to 600 MHz.
  # - Disable 8189es Wi-Fi power-save sleep jitter on mains power.
  _cpu="$DAHUA_SYS_ROOT/devices/system/cpu/cpu0/cpufreq"
  _dahua_sys_write interactive "$_cpu/scaling_governor"
  _dahua_sys_write 600000 "$_cpu/scaling_min_freq"
  _dahua_sys_write 1512000 "$_cpu/scaling_max_freq"
  _dahua_sys_write 65 "$_cpu/interactive/go_hispeed_load"
  _dahua_sys_write 1512000 "$_cpu/interactive/hispeed_freq"
  _dahua_sys_write 65 "$_cpu/interactive/target_loads"
  _dahua_sys_write 10000 "$_cpu/interactive/timer_rate"
  _dahua_sys_write 0 "$_cpu/interactive/above_hispeed_delay"
  _dahua_sys_write 80000 "$_cpu/interactive/min_sample_time"
  _dahua_sys_write 500000 "$_cpu/interactive/boostpulse_duration"
  _dahua_sys_write 1 "$_cpu/interactive/io_is_busy"

  _gpu="$DAHUA_SYS_ROOT/class/devfreq/ff400000.gpu"
  _dahua_sys_write simple_ondemand "$_gpu/governor"
  _dahua_sys_write 300000000 "$_gpu/min_freq"
  _dahua_sys_write 480000000 "$_gpu/max_freq"
  _dahua_sys_write 20 "$_gpu/polling_interval"
  _dahua_sys_write coarse_demand "$DAHUA_SYS_ROOT/devices/platform/ff400000.gpu/power_policy"

  _dahua_sys_write performance "$DAHUA_SYS_ROOT/class/devfreq/dmc/governor"

  _wifi="$DAHUA_SYS_ROOT/module/8189es/parameters"
  _dahua_sys_write 0 "$_wifi/rtw_power_mgnt"
  _dahua_sys_write 0 "$_wifi/rtw_ips_mode"
  _dahua_sys_write 0 "$_wifi/rtw_smart_ps"
}

frame_boot() {
  dahua_install_debloat_module
}

frame_boot_late() {
  dahua_install_debloat_module
  dahua_export_gpios
  dahua_tune_perf
}

if [ "${1:-}" = "boot-late" ]; then
  say() { echo "glassworks_frame: $*" >> "${GW_KMSG:-/dev/kmsg}" 2>/dev/null; }
  frame_boot_late
elif [ "${1:-}" = "shutdown" ]; then
  dahua_clean_shutdown
fi
