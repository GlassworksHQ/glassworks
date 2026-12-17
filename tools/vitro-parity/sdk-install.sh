#!/usr/bin/env bash
# Installs the parity emulator's SDK packages (draw-ci.sh), retrying only the download (#2836).
#
# sdkmanager sometimes stops a download partway. It then can't unzip the archive ("Error on ZipFile unknown
# archive"), and the shard failed before its emulator ever started. A fresh download works, so the install is tried up
# to SDK_INSTALL_ATTEMPTS times (default 3). An attempt counts only when sdkmanager exits 0 and every package's
# package.xml is in place under $ANDROID_HOME. Nothing else is retried here: the emulator's boot, the device run and
# the comparison each run once, and their failures stand.
#
# Usage: sdk-install.sh <package>...   (e.g. emulator 'system-images;android-29;default;x86_64')
set -euo pipefail
(( $# > 0 ))
attempts=${SDK_INSTALL_ATTEMPTS:-3}
[[ "$attempts" =~ ^[1-5]$ ]]
# Seconds before the next attempt, times the attempt number. Tests set 0.
delay=${SDK_INSTALL_DELAY:-10}
[[ "$delay" =~ ^[0-9]{1,2}$ ]]
sdk=${SDKMANAGER:-sdkmanager}
root=${ANDROID_HOME:?ANDROID_HOME is not set}

installed() {
  local pkg
  for pkg in "$@"; do
    [[ -f "$root/${pkg//;//}/package.xml" ]] || { echo "Missing after install: $pkg"; return 1; }
  done
}

for ((i = 1; i <= attempts; i++)); do
  if "$sdk" --install "$@" && installed "$@"; then
    if (( i > 1 )); then echo "SDK packages installed on attempt $i of $attempts."; fi
    exit 0
  fi
  if (( i < attempts )); then
    echo "::warning::Installing SDK packages ($*) failed on attempt $i of $attempts; downloading them again."
    sleep $((delay * i))
  fi
done
echo "::error::Installing SDK packages ($*) failed $attempts times."
exit 1
