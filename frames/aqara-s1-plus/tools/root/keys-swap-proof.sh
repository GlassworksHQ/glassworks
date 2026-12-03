#!/usr/bin/env bash
# Host-only proof for #1430 step 4: does adding the four upgrade files to a loader image with `magiskboot cpio add`
# (the boot writer's keys mode) give the same image, byte for byte, as patch-boot-magisk.sh's patch of the stock image
# with the new overlay? Writes only under $OUT; touches no device. Inputs: the stock 4.5.80 boot (outside the repo),
# the official Magisk v31.1 APK (hash checked), and the repo's overlay files. otbr-agent/ot-ctl are fixed stand-ins.
set -euo pipefail
REPO=${1:?usage: keys-swap-proof.sh <repo> <stock boot.img> <Magisk-v31.1.apk> <out dir>}; STOCK=${2:?stock boot.img}; APK=${3:?Magisk-v31.1.apk}; OUT=${4:?out dir}
PQV=$REPO/frame-agent/verify/out/glassworks_verify-pq-armhf
CLASSIC=$REPO/frames/aqara-s1-plus/tools/root/out/s1kiosk_verify
echo "89cefac0a318afa39fb3880c45c87b036c05bc1ebf02a7a715b7f8d7c26ac6e7  $APK" | shasum -a 256 -c - >/dev/null
rm -rf "$OUT"; mkdir -p "$OUT/x"
unzip -q "$APK" assets/boot_patch.sh assets/util_functions.sh "lib/armeabi-v7a/*" "lib/arm64-v8a/libmagiskboot.so" -d "$OUT/x"
H=$REPO/frames/aqara-s1-plus/tools/root; FA=$REPO/frame-agent
printf 'v2 loader: stands for the hybrid loader of part A\n' | cat "$FA/glassworks_loader.sh" - > "$OUT/loader-v2.sh"

prep() { # dir verifier loader with-keys: a patch-boot-magisk.sh work dir (ADB_PUBKEY=none, default boot animation)
  d=$1; mkdir -p "$d"
  cp "$OUT/x/assets/boot_patch.sh" "$OUT/x/assets/util_functions.sh" "$d/"
  cp "$OUT/x/lib/arm64-v8a/libmagiskboot.so" "$d/magiskboot"
  for b in magiskinit magisk init-ld; do cp "$OUT/x/lib/armeabi-v7a/lib$b.so" "$d/$b"; done
  cp "$OUT/x/lib/armeabi-v7a/libbusybox.so" "$d/magisk-busybox"
  cp "$H/glassworks.rc" "$H/glassworks_frame.sh" "$H/glassworks_bundle.pub" "$H/glassworks_netwatch.sh" "$H/patch-ramdisk.sh" "$d/"
  cp "$FA/glassworks_agent_lib.sh" "$FA/glassworks_firstboot.sh" "$FA/glassworks_update.sh" "$d/"
  cp "$3" "$d/glassworks_loader.sh"; cp "$2" "$d/glassworks_verify"
  cp "$REPO/frames/aqara-s1-plus/tools/radio/glassworks_agent.sh" "$d/"
  printf 'otbr-agent stand-in' > "$d/otbr-agent"; printf 'ot-ctl stand-in' > "$d/ot-ctl"; : > "$d/glassworks_adb_keys"
  cp "$REPO/branding/glass-tile/bootanimation.zip" "$d/glassworks_bootanimation.zip"
  cp "$FA/glassworks_bundle.keys" "$d/"
  {
    echo "0644 overlay.d/glassworks.rc glassworks.rc"
    echo "0644 overlay.d/sbin/glassworks_frame.sh glassworks_frame.sh"
    echo "0700 overlay.d/sbin/glassworks_loader.sh glassworks_loader.sh"
    echo "0700 overlay.d/sbin/glassworks_verify glassworks_verify"
    echo "0644 overlay.d/sbin/glassworks_bundle.pub glassworks_bundle.pub"
    [ "$4" = yes ] && echo "0644 overlay.d/sbin/glassworks_bundle.keys glassworks_bundle.keys"
    echo "0600 overlay.d/sbin/glassworks_adb_keys glassworks_adb_keys"
    echo "0644 overlay.d/sbin/glassworks_agent_lib.sh glassworks_agent_lib.sh"
    echo "0700 overlay.d/sbin/glassworks_agent.sh glassworks_agent.sh"
    echo "0700 overlay.d/sbin/otbr-agent otbr-agent"
    echo "0700 overlay.d/sbin/ot-ctl ot-ctl"
    echo "0700 overlay.d/sbin/glassworks_firstboot.sh glassworks_firstboot.sh"
    echo "0700 overlay.d/sbin/glassworks_netwatch.sh glassworks_netwatch.sh"
    echo "0700 overlay.d/sbin/glassworks_update.sh glassworks_update.sh"
    echo "0700 overlay.d/sbin/magisk-busybox magisk-busybox"
    echo "0644 overlay.d/sbin/glassworks_bootanimation.zip glassworks_bootanimation.zip"
  } > "$d/overlay.list"
}
patch() { # dir input-image [BOOTMODE]: patch-ramdisk.sh in patch-boot-magisk.sh's container
  cp "$2" "$1/boot.img"
  docker run --rm --platform linux/arm64 -e PREINITDEVICE=cache ${3:+-e BOOTMODE=$3} -v "$1":/w -w /w arm64v8/ubuntu:22.04 sh -euc '
    mkdir -p /tmp/bin && printf "#!/bin/sh\nexec sed \"s/\\r\$//\"\n" > /tmp/bin/dos2unix && chmod 755 /tmp/bin/dos2unix
    export PATH=/tmp/bin:$PATH OUTFD=1
    sh patch-ramdisk.sh' > "$1/patch.log" 2>&1
}
# A: a loader image as panels run it today (classic verifier, today's loader, no keyring)
prep "$OUT/a" "$CLASSIC" "$FA/glassworks_loader.sh" no; patch "$OUT/a" "$STOCK"
# B: the writer's keys mode on A: the four files added with magiskboot cpio, repacked
mkdir -p "$OUT/b"; cp "$OUT/a/s1-boot.img" "$OUT/b/boot.img"; cp "$OUT/x/lib/arm64-v8a/libmagiskboot.so" "$OUT/b/magiskboot"
cp "$PQV" "$OUT/b/glassworks_verify"; cp "$OUT/loader-v2.sh" "$OUT/b/glassworks_loader.sh"; cp "$FA/glassworks_bundle.keys" "$H/glassworks_frame.sh" "$OUT/b/"
docker run --rm --platform linux/arm64 -v "$OUT/b":/w -w /w arm64v8/ubuntu:22.04 sh -euc '
  chmod 755 magiskboot
  ./magiskboot unpack boot.img >/dev/null 2>&1
  ./magiskboot cpio ramdisk.cpio "add 0700 overlay.d/sbin/glassworks_verify glassworks_verify" \
    "add 0700 overlay.d/sbin/glassworks_loader.sh glassworks_loader.sh" "add 0644 overlay.d/sbin/glassworks_frame.sh glassworks_frame.sh" \
    "add 0644 overlay.d/sbin/glassworks_bundle.keys glassworks_bundle.keys"
  ./magiskboot repack boot.img s1-boot.img >/dev/null 2>&1' > "$OUT/b/patch.log" 2>&1
# C: patch-boot-magisk.sh's patch of stock with the new overlay (hybrid verifier, v2 loader, keyring after the .pub)
prep "$OUT/c" "$PQV" "$OUT/loader-v2.sh" yes; patch "$OUT/c" "$STOCK"
# D: the full re-patch of A with the new overlay (what the 0.4.3 route's patch would do to a loader image)
prep "$OUT/d" "$PQV" "$OUT/loader-v2.sh" yes; patch "$OUT/d" "$OUT/a/s1-boot.img"
# E: C under the panel's settings (BOOTMODE=true)
prep "$OUT/e" "$PQV" "$OUT/loader-v2.sh" yes; patch "$OUT/e" "$STOCK" true
for f in a b c d e; do printf '%s %s %s\n' "$f" "$(wc -c < "$OUT/$f/s1-boot.img")" "$(shasum -a 256 "$OUT/$f/s1-boot.img" | cut -c1-16)"; done
cmp -s "$OUT/b/s1-boot.img" "$OUT/c/s1-boot.img" && echo "B (cpio add on A) = C (fresh patch, new overlay): identical" || echo "B != C"
cmp -s "$OUT/d/s1-boot.img" "$OUT/c/s1-boot.img" && echo "D (re-patch of A) = C: identical" || echo "D != C"
cmp -s "$OUT/e/s1-boot.img" "$OUT/c/s1-boot.img" && echo "E (BOOTMODE=true) = C: identical" || echo "E != C"
