#!/usr/bin/env bash
# Installs the parity emulator's SDK packages (draw-ci.sh), retrying only the download (#2836).
#
# sdkmanager sometimes stops a download partway. It then can't unzip the archive ("Error on ZipFile unknown
# archive"), and the shard failed before its emulator ever started. A fresh download works, so the install is tried up
# to SDK_INSTALL_ATTEMPTS times (default 3). An attempt counts only when sdkmanager exits 0 and every package's
# package.xml is in place under $ANDROID_HOME. Nothing else is retried here: the emulator's boot, the device run and
# the comparison each run once, and their failures stand.
#
# sdkmanager only offers the newest build. A package sdk-pins.txt lists is put on the revision it names: when sdkmanager
# installed another, that build's archive is downloaded, checked against its SHA-256 and put in its place (#4054).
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

pins=${SDK_PINS:-$(dirname "${BASH_SOURCE[0]}")/sdk-pins.txt}
downloads=${SDK_DOWNLOADS:-https://dl.google.com/android/repository}

revision_of() {
  sed -n 's/^Pkg\.Revision *= *\([0-9.]*\).*/\1/p' "$1/source.properties" 2>/dev/null || true
}

# Puts package $1 on its pinned revision; one without a pin stays as it is.
pin() {
  local pkg revision archive sha dir work new
  [[ -f "$pins" && -r "$pins" ]] || { echo "::error::The pinned SDK builds can't be read from $pins."; return 1; }
  read -r pkg revision archive sha < <(awk -v p="$1" '$1 == p' "$pins") || return 0
  dir="$root/${pkg//;//}"
  if [[ "$(revision_of "$dir")" == "$revision" ]]; then return 0; fi
  echo "$pkg is $(revision_of "$dir"), not the pinned $revision: downloading that build."
  work=$(mktemp -d "$root/pin.XXXXXXXX")
  if curl -sSf --retry "$attempts" --retry-delay "$delay" --max-time 600 -o "$work/archive.zip" "$downloads/$archive" \
      && echo "$sha  $work/archive.zip" | sha256sum --check --status \
      && unzip -q "$work/archive.zip" -d "$work/new"; then
    # The archive holds one folder. sdkmanager's own record of the package stays: avdmanager looks for it.
    new=("$work"/new/*)
    [[ ${#new[@]} == 1 && -d "${new[0]}" ]] && cp "$dir/package.xml" "${new[0]}/" && rm -rf "$dir" && mv "${new[0]}" "$dir"
  fi
  rm -rf "$work"
  [[ "$(revision_of "$dir")" == "$revision" ]] || { echo "::error::$pkg $revision could not be installed from $downloads/$archive."; return 1; }
}

for ((i = 1; i <= attempts; i++)); do
  if "$sdk" --install "$@" && installed "$@"; then
    for pkg in "$@"; do pin "$pkg" || exit 1; done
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
