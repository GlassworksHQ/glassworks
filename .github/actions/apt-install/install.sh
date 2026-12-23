#!/usr/bin/env bash
# Installs $PACKAGES for action.yml, from ~/.cache/apt-archives when that holds everything (docs/ci.md, Caches).
#
# Every command says what it does and has its own time limit: on 2026-12-23 a silent `apt-get install` held the required
# `scripts` job for 29 minutes (#3673). Downloads are apart from installs, so only a command that needs no network ever
# runs dpkg. A mirror gets two tries: 90 s, then 60 s for new lists and 120 s more, which go on from the files the first
# one got. tools/ci/test/test_apt_install.py runs this with fake commands.
set -euo pipefail

d="$HOME/.cache/apt-archives"
download_limit=${APT_DOWNLOAD_LIMIT:-90}
update_limit=${APT_UPDATE_LIMIT:-60}
second_download_limit=${APT_SECOND_DOWNLOAD_LIMIT:-120}
install_limit=${APT_INSTALL_LIMIT:-180}
read -ra packages <<< "$PACKAGES"

# run LIMIT WHAT COMMAND...: a failure says how it ended, in $ended. `timeout` runs as root, so it can stop apt.
run() {
  local limit=$1 what=$2 start=$SECONDS rc=0
  shift 2
  echo "apt-install: $what (at most $limit s)"
  sudo timeout -k 10 "$limit" env DEBIAN_FRONTEND=noninteractive NEEDRESTART_SUSPEND=1 "$@" > /dev/null || rc=$?
  case $rc in
    0) echo "apt-install: done in $((SECONDS - start)) s"; return 0 ;;
    124 | 137) ended="timed out after $limit s" ;;
    *) ended="failed with exit code $rc" ;;
  esac
  echo "apt-install: $what $ended"
  return 1
}

apt=(apt-get -qq -o Dir::Cache::Archives="$d" -o APT::Sandbox::User=root
     -o Acquire::Retries=3 -o Acquire::http::Timeout=20 -o Acquire::https::Timeout=20)
get=("${apt[@]}" install -y --no-install-recommends)

download() {
  run "$1" "downloading $PACKAGES" "${get[@]}" --download-only "${packages[@]}" && return
  local files=("$d"/*.deb)
  [ -e "${files[0]}" ] || files=()
  echo "apt-install: ${#files[@]} .deb files here so far, $(du -sm "$d" | cut -f1) MB with the unfinished ones"
  return 1
}

install_offline() {
  run "$install_limit" "installing $PACKAGES from $1" "${get[@]}" --no-download "${@:2}" && return
  # dpkg refuses the next install until one that was stopped halfway is finished.
  local how_it_ended=$ended
  [[ "$ended" != timed* ]] || run "$install_limit" "finishing the interrupted install" dpkg --configure -a || true
  ended=$how_it_ended
  return 1
}

fail() {
  # rerun_flakes.py reads this line: a download that timed out reruns on a fresh runner, an install doesn't.
  echo "::error::apt-install: $1 $ended"
  exit 1
}

mkdir -p "$d/partial"
cached=("$d"/*.deb); [ -e "${cached[0]}" ] || cached=()
echo "apt-install: ${#cached[@]} .deb files restored from the cache"
# man-db rebuilds its index after each install, which can take minutes here; nothing on a runner reads it.
sudo rm -f /var/lib/man-db/auto-update

# 1. The cached files by path: apt takes them whatever version this image's lists name (a run that had to update its
#    lists saved newer ones). 2. The image's own lists, without an update. 3. Updated lists.
if [ "${#cached[@]}" -gt 0 ] && install_offline "the cached files" "${packages[@]}" "${cached[@]}"; then
  how="the cached files"
elif download "$download_limit" && install_offline "the image's package lists" "${packages[@]}"; then
  how="the image's package lists"
else
  # rerun_flakes.py judges only what follows this line.
  echo "Not from the image's package lists alone; updating them."
  # Without new lists the ones here may still do: a mirror that was slow, not a version that is gone.
  run "$update_limit" "updating the package lists" "${apt[@]}" update || true
  download "$second_download_limit" || fail "the download"
  install_offline "updated package lists" "${packages[@]}" || fail "the install"
  how="updated package lists"
fi

sudo chown -R "$(id -u):$(id -g)" "$d"
rm -rf "$d/partial" "$d/lock"
# Keep only the files of what is installed now, at that version: the next save holds exactly this set.
kept=0
for f in "$d"/*.deb; do
  [ -e "$f" ] || continue
  name=$(dpkg-deb -f "$f" Package); version=$(dpkg-deb -f "$f" Version)
  if [ "$(dpkg-query -W -f='${Version}' "$name" 2>/dev/null || true)" = "$version" ]; then kept=$((kept + 1)); else rm -f "$f"; fi
done
echo "$PACKAGES: installed from $how; ${#cached[@]} .deb files restored, $kept kept for the cache."
