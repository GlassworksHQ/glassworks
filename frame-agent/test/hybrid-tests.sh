#!/usr/bin/env bash
# The cases hybrid-run.sh runs, inside its container (repo at /repo, read-only). See hybrid-run.sh.
set -uo pipefail
R=/repo
V=$R/frame-agent/verify/out/glassworks_verify-pq-aarch64
MB="python3 $R/frame-agent/make-bundle.py"
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
pass=0; failed=0
check() { local name=$1; shift; if "$@" >/dev/null 2>&1; then pass=$((pass + 1)); else failed=$((failed + 1)); echo "FAIL: $name"; fi; }
not() { ! "$@"; }
rc() { "$@" >/dev/null 2>&1; echo $?; }
pub() { openssl pkey -in "$1" -pubout -outform DER | tail -c 32 | xxd -p -c 64; }

cd "$T" || exit 1
for k in A B; do
  openssl genpkey -algorithm ed25519 -out ed$k.pem 2>/dev/null
  openssl genpkey -algorithm SLH-DSA-SHA2-128s -out pq$k.pem 2>/dev/null
done
pub edA.pem > edA.pub
echo "$(pub edA.pem) $(pub pqA.pem)" > ringA
printf '%s %s\n%s %s\n' "$(pub edB.pem)" "$(pub pqB.pem)" "$(pub edA.pem)" "$(pub pqA.pem)" > ringBA
echo "$(pub edA.pem) $(pub pqB.pem)" > ringX
printf '#!/system/bin/sh\necho agent\n' > agent.sh

echo "--- make-bundle.py --pq-key"
check "a hybrid frame bundle is signed and checked against the keyring" \
  $MB --frame aqara-s1-plus --frame-version 1.0.1 --key edA.pem --pubkey edA.pub --pq-key pqA.pem --keyring ringA \
    --out h1 --created test --file services/agent.sh=agent.sh:0700
B=h1/frame-bundle
check "...manifest.pqsig is one line of 15712 hex digits" test "$(head -c 15712 $B/manifest.pqsig | tr -d 0-9a-f | wc -c)/$(wc -c < $B/manifest.pqsig)" = "0/15713"
check "...manifest.sig is unchanged: what Ed25519-only loaders check" "$V" edA.pub $B/manifest $B/manifest.sig
check "...the hybrid verifier accepts both signatures" "$V" --hybrid ringA $B/manifest $B/manifest.sig $B/manifest.pqsig
check "...with the pair on a keyring's later line (a backup pair before it)" "$V" --hybrid ringBA $B/manifest $B/manifest.sig $B/manifest.pqsig
check "...and refuses a keyring line whose SLH-DSA key is another" test "$(rc "$V" --hybrid ringX $B/manifest $B/manifest.sig $B/manifest.pqsig)" = 1

$MB --frame aqara-s1-plus --frame-version 1.0.1 --key edA.pem --out e1 --created test --file services/agent.sh=agent.sh:0700 >/dev/null
check "an Ed25519-only bundle has no manifest.pqsig" test ! -e e1/frame-bundle/manifest.pqsig
check "...and the hybrid verifier refuses it" test "$(rc "$V" --hybrid ringA e1/frame-bundle/manifest e1/frame-bundle/manifest.sig e1/frame-bundle/manifest.pqsig)" = 2
$MB --frame aqara-s1-plus --frame-version 1.0.2 --key edA.pem --pq-key pqA.pem --out h2 --created test --file services/agent.sh=agent.sh:0700 >/dev/null
check "...even with an SLH-DSA signature taken from another bundle" \
  test "$(rc "$V" --hybrid ringA e1/frame-bundle/manifest e1/frame-bundle/manifest.sig h2/frame-bundle/manifest.pqsig)" = 1
cp -r h1 h1x; sed -i 's/^created test$/created evil/' h1x/frame-bundle/manifest
check "...or a manifest edited after signing" test "$(rc "$V" --hybrid ringA h1x/frame-bundle/manifest h1x/frame-bundle/manifest.sig h1x/frame-bundle/manifest.pqsig)" = 1

check "make-bundle refuses a keyring the signatures don't match" \
  not $MB --frame aqara-s1-plus --frame-version 1.0.1 --key edA.pem --pq-key pqA.pem --keyring ringX --out x1 --file services/agent.sh=agent.sh:0700
check "...--keyring without --pq-key" not $MB --frame aqara-s1-plus --frame-version 1.0.1 --key edA.pem --keyring ringA --out x2 --file services/agent.sh=agent.sh:0700
openssl genpkey -algorithm SLH-DSA-SHAKE-128s -out shake.pem 2>/dev/null
check "...an SLH-DSA-SHAKE-128s key (same signature length)" not $MB --frame aqara-s1-plus --frame-version 1.0.1 --key edA.pem --pq-key shake.pem --out x7 --file services/agent.sh=agent.sh:0700
printf '%s %s\r\n' "$(pub edA.pem)" "$(pub pqA.pem)" > ring.crlf
check "...a CRLF keyring, which the verifier refuses too" not $MB --frame aqara-s1-plus --frame-version 1.0.1 --key edA.pem --pq-key pqA.pem --keyring ring.crlf --out x8 --file services/agent.sh=agent.sh:0700
check "...an Ed25519 key as the SLH-DSA key" not $MB --frame aqara-s1-plus --frame-version 1.0.1 --key edA.pem --pq-key edB.pem --out x3 --file services/agent.sh=agent.sh:0700
check "...--pq-key on the old radio bundle" not $MB --version 100 --force --key edA.pem --pq-key pqA.pem --out x4 --file s1kiosk_radio.sh=agent.sh:0700
check "...manifest.pqsig as a bundle path" not $MB --frame aqara-s1-plus --frame-version 1.0.1 --key edA.pem --out x5 --file manifest.pqsig=agent.sh
printf '%s %s\n' "$(pub edA.pem)" "$(pub pqA.pem)" > ring.bad; printf 'x\n' >> ring.bad
check "...a keyring with a line that isn't a key pair" not $MB --frame aqara-s1-plus --frame-version 1.0.1 --key edA.pem --pq-key pqA.pem --keyring ring.bad --out x6 --file services/agent.sh=agent.sh:0700

echo "--- frame-bundle.sh with PQ_KEY"
mkdir -p radio sisdk/lib
printf otbr > radio/otbr-agent; printf ctl > radio/ot-ctl; printf apk > radio/hotspot-name.apk
printf '#!/bin/sh\n' > sisdk/zigbeed.sh; printf ld > sisdk/lib/ld-linux-armhf.so.3; printf c > sisdk/lib/libc.so.6; printf cpc > sisdk/lib/libcpc.so.3
chmod 0755 sisdk/zigbeed.sh sisdk/lib/ld-linux-armhf.so.3
FB=$R/frames/aqara-s1-plus/tools/radio/frame-bundle.sh
check "the S1's frame bundle is hybrid-signed when PQ_KEY is set" env PQ_KEY=pqA.pem KEYRING=ringA SOURCE_DATE_EPOCH=0 "$FB" 3.0.0 edA.pem rel radio sisdk edA.pub
Z=rel/frame-bundle-aqara-s1-plus-3.0.0.zip
python3 -c 'import sys, zipfile; zipfile.ZipFile(sys.argv[1]).extractall(sys.argv[2])' "$Z" relx 2>/dev/null
check "...its zip carries manifest.pqsig" test -s relx/manifest.pqsig
check "...which, with the zip's manifest and manifest.sig, passes the hybrid verifier" "$V" --hybrid ringA relx/manifest relx/manifest.sig relx/manifest.pqsig
check "...and manifest.sig alone passes an Ed25519-only loader's check" "$V" edA.pub relx/manifest relx/manifest.sig
check "without PQ_KEY the zip has no manifest.pqsig, as before" env SOURCE_DATE_EPOCH=0 "$FB" 3.0.0 edA.pem rel2 radio sisdk edA.pub
check "..." python3 -c 'import sys, zipfile; n = zipfile.ZipFile(sys.argv[1]).namelist(); sys.exit(not ("manifest.sig" in n and "manifest.pqsig" not in n))' rel2/frame-bundle-aqara-s1-plus-3.0.0.zip

echo "--- Shelly XL frame-bundle.sh and hybrid loader"
mkdir -p xlov
printf HN > xlov/hotspot-name.apk; printf BS > xlov/boot-strings.apk
XLB=$R/frames/shelly-wall-display-xl/tools/root/frame-bundle.sh
check "XL frame-bundle.sh refuses to sign without PQ_KEY" \
  not env KEYRING=ringA OVERLAYS_DIR="$T/xlov" SOURCE_DATE_EPOCH=0 "$XLB" 0.2.0 edA.pem xl0
check "XL frame-bundle.sh builds a hybrid zip (including with release.yml's empty 6th arg)" \
  env PQ_KEY=pqA.pem KEYRING=ringA OVERLAYS_DIR="$T/xlov" SOURCE_DATE_EPOCH=0 "$XLB" 0.2.0 edA.pem xl1 radio sisdk ""
XLZ=xl1/frame-bundle-shelly-wall-display-xl-0.2.0.zip
python3 -c 'import sys, zipfile; zipfile.ZipFile(sys.argv[1]).extractall(sys.argv[2])' "$XLZ" xlx 2>/dev/null
check "...XL zip carries manifest.pqsig and both overlays" test -s xlx/manifest.pqsig -a -s xlx/hotspot-name.apk -a -s xlx/boot-strings.apk
check "...and passes the hybrid verifier" "$V" --hybrid ringA xlx/manifest xlx/manifest.sig xlx/manifest.pqsig
check "...and passes against a keyring whose matching pair is on line 2" "$V" --hybrid ringBA xlx/manifest xlx/manifest.sig xlx/manifest.pqsig
# Loader check with XL's real glassworks_frame.sh + keyring (no glassworks_bundle.pub)
mkdir -p xlboot xlroot
cp "$R/frame-agent/glassworks_loader.sh" xlboot/glassworks_loader.sh
cp "$R/frames/shelly-wall-display-xl/tools/root/glassworks_frame.sh" xlboot/glassworks_frame.sh
cp "$V" xlboot/glassworks_verify
cp ringA xlboot/glassworks_bundle.keys
chmod 0755 xlboot/glassworks_loader.sh xlboot/glassworks_verify
check "XL hybrid loader accepts the signed XL bundle" \
  env GW_ROOT="$T/xlroot" GW_SH=/bin/sh sh xlboot/glassworks_loader.sh check "$T/xlx"
cp -r xlx xlx_nopq; rm -f xlx_nopq/manifest.pqsig
check "...refuses an Ed25519-only XL bundle (no manifest.pqsig)" \
  not env GW_ROOT="$T/xlroot" GW_SH=/bin/sh sh xlboot/glassworks_loader.sh check "$T/xlx_nopq"
cp -r xlx xlx_badpq; cp h2/frame-bundle/manifest.pqsig xlx_badpq/manifest.pqsig
check "...refuses a mismatched SLH-DSA signature" \
  not env GW_ROOT="$T/xlroot" GW_SH=/bin/sh sh xlboot/glassworks_loader.sh check "$T/xlx_badpq"
check "...refuses an S1-framed hybrid bundle on XL" \
  not env GW_ROOT="$T/xlroot" GW_SH=/bin/sh sh xlboot/glassworks_loader.sh check "$T/relx"

echo "hybrid signing: $pass passed, $failed failed"
[ "$failed" = 0 ]
