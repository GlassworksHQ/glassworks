# shellcheck shell=sh disable=SC2034
# Frame configuration and hooks for Dahua VTH5341G-W (Rockchip PX30, Android 8.1), sourced by frame-agent scripts.
FRAME_ID=dahua-vth5341g
BOOT_FRAME_VERSION=0.1.0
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
DAHUA_GPIO_ROOT=${GW_GPIO_ROOT:-/sys/class/gpio}
DAHUA_IIO_TAMPER=${GW_IIO_TAMPER:-/sys/bus/iio/devices/iio:device0/in_voltage1_raw}
DAHUA_APP_DIRS="DHPalBridge LamyDvrServer LamyExNetwork LamyProxyServer"
DAHUA_PRIV_APP_DIRS="Alarm AndroidMonitor DHFactoryTest DHRpcServer HomeLauncher Infomation LamyAlarmServer LamyAudioServer LamyConfigManager LamyCoreServer LamyEncoderProxy LamyEthernet LamyLogServer LamyTalkServer LamyUserManagerService ProjectSettings VTHProvisionN VideoIntercom"
DAHUA_OUTPUT_GPIOS="13 17"
DAHUA_INPUT_GPIOS="99 101 103 104 105 108 110 111"

dahua_install_debloat_module() {
  [ -f "$DAHUA_DEBLOAT_MOD/module.prop" ] && return 0
  mkdir -p "$DAHUA_DEBLOAT_MOD" 2>/dev/null || return 0
  cat <<'EOF' > "$DAHUA_DEBLOAT_MOD/module.prop"
id=glassworks_dahua_debloat
name=Glassworks Dahua Debloat
version=0.1.0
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
}

dahua_export_gpios() {
  # Unload Dahua's lamydriver.ko so all 10 wired I/O pins are owned by standard Linux /sys/class/gpio.
  rmmod lamydriver 2>/dev/null || true
  for g in $DAHUA_OUTPUT_GPIOS; do
    [ -d "$DAHUA_GPIO_ROOT/gpio$g" ] || echo "$g" > "$DAHUA_GPIO_ROOT/export" 2>/dev/null || true
    if [ -d "$DAHUA_GPIO_ROOT/gpio$g" ]; then
      echo out > "$DAHUA_GPIO_ROOT/gpio$g/direction" 2>/dev/null || true
      chmod 0666 "$DAHUA_GPIO_ROOT/gpio$g/value" 2>/dev/null || true
    fi
  done
  for g in $DAHUA_INPUT_GPIOS; do
    [ -d "$DAHUA_GPIO_ROOT/gpio$g" ] || echo "$g" > "$DAHUA_GPIO_ROOT/export" 2>/dev/null || true
    if [ -d "$DAHUA_GPIO_ROOT/gpio$g" ]; then
      echo in > "$DAHUA_GPIO_ROOT/gpio$g/direction" 2>/dev/null || true
      chmod 0444 "$DAHUA_GPIO_ROOT/gpio$g/value" 2>/dev/null || true
    fi
  done
  chmod 0444 "$DAHUA_IIO_TAMPER" 2>/dev/null || true
}

frame_boot() {
  dahua_install_debloat_module
}

frame_boot_late() {
  dahua_install_debloat_module
  dahua_export_gpios
}

if [ "${1:-}" = "boot-late" ]; then
  say() { echo "glassworks_frame: $*" >> "${GW_KMSG:-/dev/kmsg}" 2>/dev/null; }
  frame_boot_late
fi
