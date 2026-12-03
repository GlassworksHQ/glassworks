#!/usr/bin/env bash
# Builds static musl Ed25519 + TOCTOU-safe file-copy verifier binaries (glassworks_verify) for rooted
# Glassworks frames (frame-agent/README.md). Supports 32-bit ARM (armhf / armeabi-v7a) and 64-bit ARM
# (aarch64 / arm64-v8a). Source: frame-agent/verify/glassworks_verify.c.
#
#   frame-agent/verify/build.sh                                   # armhf -> frame-agent/verify/out/glassworks_verify-armhf
#   frame-agent/verify/build.sh --arch aarch64                    # aarch64 -> frame-agent/verify/out/glassworks_verify-aarch64
#   frame-agent/verify/build.sh --arch all                        # both armhf and aarch64
#   frame-agent/verify/build.sh --arch armhf --out DIR --name N   # custom output directory and binary name
#   frame-agent/verify/build.sh --pq [--arch ...]                 # hybrid -> out/glassworks_verify-pq-<arch>
#
# --pq builds the hybrid verifier (#1430): the same binary plus `--hybrid`, which requires an Ed25519 and an
# SLH-DSA-SHA2-128s signature from one key pair of a keyring. Without --pq the output is byte for byte the
# Ed25519-only verifier Kiln pins (armhf: kiln/assets.lock.json "verify").
#
# Third-party input, fetched at build time and hash-checked (nothing vendored):
#   Monocypher 4.0.3  https://monocypher.org/download/monocypher-4.0.3.tar.gz
#   sha256 8cc9bc341a66249016db9bd70e9142d8d0aef9945973744b1ac05dbc55d8ee66
#   License: CC0-1.0 or BSD-2-Clause (the binary carries the BSD notice in out/NOTICE.<name>).
#   --pq only: slhdsa-c (FIPS 205 SLH-DSA), commit dbfe42e6b0268ba31d568166550ee5bffa3be67d
#   https://github.com/pq-code-package/slhdsa-c, archive sha256 below. License: Apache-2.0 OR ISC OR MIT
#   (used under MIT; the notice goes in out/NOTICE.<name>).
# Toolchain: pinned Alpine 3.20 (musl, gcc) containers so the result is static and needs nothing from
# Android. Self-test: RFC 8032 vectors 1-3, tampered message/signature/key, OpenSSL 3 Ed25519 signature,
# and --copy/--move TOCTOU checks. --pq adds hybrid checks against keys and signatures made by OpenSSL 3.5
# (FIPS 205 SLH-DSA), in a pinned Alpine 3.22 container, so the host needs no OpenSSL 3.5.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
ARCH=armhf
OUT="$HERE/out"
NAME=""
W_BASE="${VERIFY_BUILD:-$HERE/.build}"
MONO_VER=4.0.3
MONO_URL=https://monocypher.org/download/monocypher-$MONO_VER.tar.gz
MONO_SHA256=8cc9bc341a66249016db9bd70e9142d8d0aef9945973744b1ac05dbc55d8ee66
IMAGE_ARMHF=arm32v7/alpine:3.20@sha256:9c6dfd553de893ca76841b515e379350d234939c92d47f817069cb56221c3feb
IMAGE_AARCH64=arm64v8/alpine:3.20@sha256:45e09956dc667c5eff3583c9d94830261fb1ca0be10a0a7db36266edf5de9e1d
OPENSSL=${OPENSSL:-openssl}
PQ=0
SLH_COMMIT=dbfe42e6b0268ba31d568166550ee5bffa3be67d
SLH_URL=https://github.com/pq-code-package/slhdsa-c/archive/$SLH_COMMIT.tar.gz
SLH_SHA256=94c4c971c3669ff931e14421c9841d1b6f753e77d492741ba94b1f59085d2115
SLH_SRC="sha2_256.c sha2_512.c sha3_api.c sha3_f1600.c slh_dsa.c slh_sha2.c slh_shake.c"
# OpenSSL 3.5 (SLH-DSA) for the --pq self-test's keys and signatures; runs on the host's own platform.
IMAGE_OSSL35=alpine:3.22@sha256:49340b346798875b5592e5d420241f2f9cfba5f47e62ebb1446a1b34734e898f

while [ $# -gt 0 ]; do
  case "$1" in
    --arch) ARCH=${2:?missing arch}; shift 2 ;;
    --out) OUT=${2:?missing out dir}; shift 2 ;;
    --name) NAME=${2:?missing binary name}; shift 2 ;;
    --pq) PQ=1; shift ;;
    -h|--help)
      echo "usage: $0 [--pq] [--arch armhf|aarch64|all] [--out DIR] [--name BINARY_NAME]" >&2; exit 0 ;;
    *) echo "unknown option: $1" >&2; exit 2 ;;
  esac
done

case "$ARCH" in
  armhf|aarch64|all) ;;
  *) echo "unsupported --arch '$ARCH' (want armhf, aarch64, or all)" >&2; exit 2 ;;
esac
[ "$ARCH" = all ] && [ -n "$NAME" ] && { echo "--name cannot be combined with --arch all" >&2; exit 2; }

command -v docker >/dev/null || { echo "docker not found" >&2; exit 1; }
"$OPENSSL" version | grep -q '^OpenSSL 3' || { echo "need OpenSSL 3 (OPENSSL=<path>) for the self-test" >&2; exit 1; }
sha() { shasum -a 256 "$1" | awk '{print $1}'; }
mkdir -p "$W_BASE" "$OUT"

TGZ="$W_BASE/monocypher-$MONO_VER.tar.gz"
if [ ! -f "$TGZ" ] || [ "$(sha "$TGZ")" != "$MONO_SHA256" ]; then
  curl -fsSL --retry 3 -o "$TGZ.part" "$MONO_URL" && mv "$TGZ.part" "$TGZ"
fi
[ "$(sha "$TGZ")" = "$MONO_SHA256" ] || { echo "HASH MISMATCH $TGZ" >&2; exit 1; }
SLH_TGZ="$W_BASE/slhdsa-c-$SLH_COMMIT.tar.gz"
if [ "$PQ" = 1 ]; then
  if [ ! -f "$SLH_TGZ" ] || [ "$(sha "$SLH_TGZ")" != "$SLH_SHA256" ]; then
    curl -fsSL --retry 3 -o "$SLH_TGZ.part" "$SLH_URL" && mv "$SLH_TGZ.part" "$SLH_TGZ"
  fi
  [ "$(sha "$SLH_TGZ")" = "$SLH_SHA256" ] || { echo "HASH MISMATCH $SLH_TGZ" >&2; exit 1; }
fi

# Keys and signatures for the --pq self-test, made by OpenSSL 3.5. Two key pairs, A (the release pair) and
# B (a backup pair); m signed by both pairs, and by A's Ed25519 key over another message.
pq_vectors() {
  docker run --rm -v "$1":/t -w /t "$IMAGE_OSSL35" sh -euc '
    apk add --no-cache openssl >/dev/null
    openssl version | grep -q "^OpenSSL 3\.[5-9]" || { echo "need OpenSSL 3.5+ for SLH-DSA, got $(openssl version)"; exit 1; }
    pub() { openssl pkey -in "$1" -pubout -outform DER | tail -c 32 | od -An -tx1 -v | tr -d " \n"; }
    sign() { openssl pkeyutl -sign -inkey "$1" -rawin -in "$2" | od -An -tx1 -v | tr -d " \n"; echo; }
    printf "GLASSWORKS-BUNDLE 1\nversion 1\n" > m; printf "GLASSWORKS-BUNDLE 1\nversion 2\n" > m2
    for k in A B; do
      openssl genpkey -algorithm ed25519 -out ed$k.pem 2>/dev/null
      openssl genpkey -algorithm SLH-DSA-SHA2-128s -out pq$k.pem 2>/dev/null
      sign ed$k.pem m > m.ed$k; sign pq$k.pem m > m.pq$k
    done
    sign edA.pem m2 > m2.edA; sign pqA.pem m2 > m2.pqA
    edA=$(pub edA.pem) pqA=$(pub pqA.pem) edB=$(pub edB.pem) pqB=$(pub pqB.pem)
    echo "$edA $pqA" > ringA
    printf "%s %s\n%s %s\n" "$edB" "$pqB" "$edA" "$pqA" > ringBA
    printf "%s %s\n%s %s\n" "$edA" "$pqB" "$edB" "$pqA" > ringX
    printf "%s %s" "$edA" "$pqA" > ringA.nonl
    printf "%s %s\n%s %s\n%s %s\n%s %s\n%s %s\n" "$edB" "$pqB" "$edB" "$pqB" "$edB" "$pqB" "$edB" "$pqB" "$edA" "$pqA" > ring5
    printf "%s  %s\n" "$edA" "$pqA" > ring.badsep
    printf "%s %s\n\n" "$edA" "$pqA" > ring.blank
    rm -f ./*.pem'
}

build_one() {
  local arch=$1 bin_name=$2 platform image W T
  case "$arch" in
    armhf) platform=linux/arm/v7; image=$IMAGE_ARMHF ;;
    aarch64) platform=linux/arm64/v8; image=$IMAGE_AARCH64 ;;
  esac
  W="$W_BASE/$arch"
  rm -rf "$W/src" "$W/test" && mkdir -p "$W/src" "$W/test"
  tar xzf "$TGZ" -C "$W/src" --strip-components=1
  cp "$HERE/glassworks_verify.c" "$W/src/s1kiosk_verify.c"
  local pq_cflags="" pq_src=""
  if [ "$PQ" = 1 ]; then
    mkdir "$W/src/slh" && tar xzf "$SLH_TGZ" -C "$W/src/slh" --strip-components=1
    pq_cflags="-DGLASSWORKS_PQ -Islh"
    for f in $SLH_SRC; do pq_src="$pq_src slh/$f"; done
  fi

  # A message signed with OpenSSL (Ed25519, raw input) and a throwaway key, for the self-test.
  T="$W/test"
  "$OPENSSL" genpkey -algorithm ed25519 -out "$T/k.pem" 2>/dev/null
  "$OPENSSL" pkey -in "$T/k.pem" -pubout -outform DER | tail -c 32 | xxd -p -c 64 > "$T/ossl.pub"
  printf 'GLASSWORKS-BUNDLE 1\nversion 1\n' > "$T/ossl.msg"
  "$OPENSSL" pkeyutl -sign -inkey "$T/k.pem" -rawin -in "$T/ossl.msg" | xxd -p -c 128 > "$T/ossl.sig"
  rm -f "$T/k.pem"
  [ "$PQ" = 1 ] && pq_vectors "$T"

  docker run --rm --platform "$platform" -e PQ="$PQ" -e PQ_CFLAGS="$pq_cflags" -e PQ_SRC="$pq_src" \
      -v "$W":/w -w /w/src "$image" sh -euc '
    apk add --no-cache gcc musl-dev binutils >/dev/null
    # shellcheck disable=SC2086
    gcc -std=c99 -Os -static -s -Wall -Wextra -Werror -ffile-prefix-map=/w/src=. $PQ_CFLAGS \
        -Isrc/optional -Isrc -o /w/glassworks_verify \
        s1kiosk_verify.c src/monocypher.c src/optional/monocypher-ed25519.c $PQ_SRC
    gcc --version | head -1 > /w/gcc-version.txt
    V=/w/glassworks_verify; T=/w/test; cd $T
    ok()  { "$V" "$@" 2>/dev/null || { echo "FAIL (want valid): $*"; exit 1; }; }
    bad() { set +e; "$V" "$@" 2>/dev/null; r=$?; set -e; [ $r = 1 ] || { echo "FAIL (want 1, got $r): $*"; exit 1; }; }
    err() { set +e; "$V" "$@" 2>/dev/null; r=$?; set -e; [ $r = 2 ] || { echo "FAIL (want 2, got $r): $*"; exit 1; }; }
    # RFC 8032 section 7.1, TEST 1-3
    echo d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a > t1.pub; : > t1.msg
    echo e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e065224901555fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b > t1.sig
    echo 3d4017c3e843895a92b70aa74d1b7ebc9c982ccf2ec4968cc0cd55f12af4660c > t2.pub; printf "\162" > t2.msg
    echo 92a009a9f0d4cab8720e820b5f642540a2b27b5416503f8fb3762223ebdb69da085ac1e43e15996e458f3613d0f11d8c387b2eaeb4302aeeb00d291612bb0c00 > t2.sig
    echo fc51cd8e6218a1a38da47ed00230f0580816ed13ba3303ac5deb911548908025 > t3.pub; printf "\257\202" > t3.msg
    echo 6291d657deec24024827e69c3abe01a30ce548a284743a445e3680d7db5ac3ac18ff9b538d16f290ae67f760984dc6594a7c15e9716ed28dc027beceea1ec40a > t3.sig
    for t in t1 t2 t3; do ok $t.pub $t.msg $t.sig; done
    ok ossl.pub ossl.msg ossl.sig
    printf x >> ossl.msg; bad ossl.pub ossl.msg ossl.sig                  # tampered message
    bad t2.pub t3.msg t3.sig                                              # wrong key
    sed "s/^e/f/" t1.sig > t1x.sig; bad t1.pub t1.msg t1x.sig             # tampered signature
    echo zz > junk; err junk t1.msg t1.sig; err t1.pub t1.msg junk        # not hex
    err t1.pub /nonexistent t1.sig
    ln -s t1.msg link.msg; err t1.pub link.msg t1.sig                     # symlink refused
    head -c 1048577 /dev/zero > big.msg; err t1.pub big.msg t1.sig        # over 1 MiB
    err t1.pub t1.msg                                                     # usage
    # --copy/--move: what root services take from the kiosk (uid 10050)
    rc() { set +e; timeout 10 "$V" "$@" >/tmp/out 2>/dev/null; r=$?; set -e; echo $r; }
    want() { w=$1; shift; r=$(rc "$@"); [ "$r" = "$w" ] || { echo "FAIL (want $w, got $r): $*"; exit 1; }; }
    A=/tmp/app; rm -rf $A /tmp/d*; mkdir -p $A/files/radio; printf hello > $A/files/radio/f; chown -R 10050:10050 $A
    want 0 --copy $A files/radio/f 10050 5 /tmp/d1; [ "$(cat /tmp/d1)" = hello ] && grep -q "^5 " /tmp/out
    [ "$(stat -c %a:%u /tmp/d1)" = 600:0 ] || { echo "FAIL dest mode"; exit 1; }
    want 0 --copy $A files/radio/f 10050 max:10 /tmp/d2
    want 4 --copy $A files/radio/f 10050 4 /tmp/d3; [ ! -e /tmp/d3 ]       # wrong size
    want 4 --copy $A files/radio/f 10050 max:4 /tmp/d3
    want 4 --copy $A files/radio/f 10051 5 /tmp/d3                        # another uid
    want 3 --copy $A files/radio/nope 10050 5 /tmp/d3                     # absent
    want 3 --copy $A files/none/f 10050 5 /tmp/d3
    want 2 --copy $A files/radio/f 10050 5 /tmp/d1                        # dest exists
    ln -s /dev/zero $A/files/radio/z; want 4 --copy $A files/radio/z 10050 max:999 /tmp/d3   # symlinked file
    mkdir -p /tmp/elsewhere; printf hello > /tmp/elsewhere/f; chown -R 10050 /tmp/elsewhere
    ln -s /tmp/elsewhere $A/files/link; want 4 --copy $A files/link/f 10050 5 /tmp/d3        # symlinked dir
    mkfifo $A/files/radio/fifo; chown 10050 $A/files/radio/fifo
    want 4 --copy $A files/radio/fifo 10050 max:9 /tmp/d3                 # FIFO: refused, never blocks
    ln $A/files/radio/f $A/files/radio/hl; want 4 --copy $A files/radio/f 10050 5 /tmp/d3; rm $A/files/radio/hl
    chown 0 $A/files/radio/f; want 4 --copy $A files/radio/f 10050 5 /tmp/d3; chown 10050 $A/files/radio/f
    chown 0 $A/files/radio; want 4 --copy $A files/radio/f 10050 5 /tmp/d3; chown 10050 $A/files/radio
    want 2 --copy $A ../app/files/radio/f 10050 5 /tmp/d3                # .. refused
    want 2 --copy $A files/../files/radio/f 10050 5 /tmp/d3
    want 0 --move $A files/radio/f 10050 5 /tmp/d4; [ ! -e $A/files/radio/f ] && [ "$(cat /tmp/d4)" = hello ]
    if [ "$PQ" = 1 ]; then
      cd $T
      ok  --hybrid ringA m m.edA m.pqA
      ok  --hybrid ringBA m m.edA m.pqA                                   # the pair on a later line
      ok  --hybrid ringBA m m.edB m.pqB
      ok  --hybrid ringA.nonl m m.edA m.pqA                               # no final newline
      bad --hybrid ringA m m.edB m.pqA                                    # Ed25519 from another key
      bad --hybrid ringA m m.edA m.pqB                                    # SLH-DSA from another key
      bad --hybrid ringA m m2.edA m.pqA                                   # Ed25519 over another message
      bad --hybrid ringA m m.edA m2.pqA                                   # SLH-DSA over another message
      bad --hybrid ringX m m.edA m.pqA                                    # each half on a different line
      cp m mx; printf x >> mx; bad --hybrid ringA mx m.edA m.pqA          # tampered message
      c=$(cut -c4001 m.pqA); if [ "$c" = 0 ]; then c=1; else c=0; fi
      printf "%s%s%s\\n" "$(cut -c1-4000 m.pqA)" "$c" "$(cut -c4002- m.pqA)" > pqx
      bad --hybrid ringA m m.edA pqx                                      # tampered SLH-DSA signature
      err --hybrid ringA m m.edA m.edA                                    # an Ed25519 signature as the SLH-DSA one
      head -c 15710 m.pqA > short; err --hybrid ringA m m.edA short       # too short
      { cat m.pqA; echo 00; } | tr -d "\n" > long; err --hybrid ringA m m.edA long
      sed "s/^./g/" m.pqA > nothex; err --hybrid ringA m m.edA nothex
      err --hybrid ring5 m m.edA m.pqA                                    # five pairs: at most four
      err --hybrid ring.badsep m m.edA m.pqA
      err --hybrid ring.blank m m.edA m.pqA
      : > empty; err --hybrid empty m m.edA m.pqA
      err --hybrid ringA /nonexistent m.edA m.pqA
      err --hybrid ringA m m.edA /nonexistent
      ln -s m.pqA link.pq; err --hybrid ringA m m.edA link.pq             # symlink refused
      err --hybrid ringA m m.edA                                          # usage
      echo "hybrid self-test passed"
    fi
    echo "self-test passed"'

  install -m 0755 "$W/glassworks_verify" "$OUT/$bin_name"
  {
    echo "$bin_name ($arch): built $(date -u +%FT%TZ) by frame-agent/verify/build.sh"
    echo "source: frame-agent/verify/glassworks_verify.c (MIT, this repository)"
    echo "crypto: Monocypher $MONO_VER ($MONO_URL, sha256 $MONO_SHA256)"
    [ "$PQ" = 1 ] && echo "crypto: slhdsa-c $SLH_COMMIT ($SLH_URL, sha256 $SLH_SHA256)"
    echo "toolchain: $image, $(cat "$W/gcc-version.txt"), static musl"
    echo "sha256 $(sha "$OUT/$bin_name")  $bin_name"
  } > "$OUT/BUILD-INFO.$bin_name.txt"
  {
    echo "$bin_name contains Monocypher $MONO_VER, used under the 2-clause BSD licence:"
    echo
    sed -n '/^Licence 1/,/^Licence 2/p' "$W/src/LICENCE.md" | sed '$d'
    if [ "$PQ" = 1 ]; then
      echo "and slhdsa-c $SLH_COMMIT (https://github.com/pq-code-package/slhdsa-c), used under the MIT licence:"
      echo
      sed -n '/^MIT license/,/^Apache-2.0 license/p' "$W/src/slh/LICENSE" | sed '$d'
    fi
    echo "and musl libc (MIT): https://musl.libc.org/ (Alpine 3.20 package musl)."
  } > "$OUT/NOTICE.$bin_name"
  cat "$OUT/BUILD-INFO.$bin_name.txt"
  file "$OUT/$bin_name" 2>/dev/null || true
}

P=""; [ "$PQ" = 1 ] && P=pq-
if [ "$ARCH" = all ]; then
  build_one armhf "glassworks_verify-${P}armhf"
  build_one aarch64 "glassworks_verify-${P}aarch64"
else
  build_one "$ARCH" "${NAME:-glassworks_verify-$P$ARCH}"
fi
