#!/usr/bin/env bash
# Checks the Google Play build's app bundle (#1499, docs/releasing.md "Google Play"): dev.glassworks.play, targetSdk
# 36 with the onBackPressed opt-out, none of the permissions Play's policies refuse, no update receiver, GeckoView
# for exactly the frame's ABIs, R8's shrinking with Vitro's code in Vitro's classes (r8-mapping.py) and no renamed class
# called by its old name (check_class_names.py), no updater of Glassworks Pocket's, no class loader but the official shards compiled in
# (check_shard_dex.py), and every native library 16 KB-aligned, Intercom's in each ABI and each ABI's download within its
# budget (check_play_natives.py), and every Java name the Intercom shard's native code reaches by name kept by R8
# (check_jni_names.py, #2483). PR CI checks the unsigned bundle; play-bundle.yml the signed one it hands over.
#   tools/release/check-play-bundle.sh <aab>
#   tools/release/check-play-bundle.sh --version 1.1.1 --signed <aab>   also its version and Glassworks' release key
#   tools/release/check-play-bundle.sh --github-apk release.apk <aab>   also check the GitHub host is present
# Needs python3, java (bundletool, keytool, jarsigner), unzip and jq. bundletool is downloaded once, pinned by its digest.
set -euo pipefail
usage="usage: check-play-bundle.sh [--version X.Y.Z] [--signed] [--github-apk release.apk] <aab>"
version='' signed=false github=()
while [ $# -gt 1 ]; do
  case "$1" in
    --version) version="${2:?$usage}"; shift 2 ;;
    --signed) signed=true; shift ;;
    --github-apk) github=(--github-apk "${2:?$usage}"); shift 2 ;;
    *) echo "$usage" >&2; exit 2 ;;
  esac
done
aab="${1:?$usage}"
[ -f "$aab" ] || { echo "::error::no bundle at $aab"; exit 1; }
here="$(cd "$(dirname "$0")" && pwd)" root="$(cd "$here/../.." && pwd)"
fail() { echo "::error::$aab: $*"; exit 1; }

python3 "$here/check_shard_dex.py" "$aab" "${github[@]}"

BUNDLETOOL_URL=https://github.com/google/bundletool/releases/download/1.18.3/bundletool-all-1.18.3.jar
BUNDLETOOL_SHA256=a099cfa1543f55593bc2ed16a70a7c67fe54b1747bb7301f37fdfd6d91028e29
bundletool="${RUNNER_TEMP:-${TMPDIR:-/tmp}}/bundletool-1.18.3.jar"
if ! echo "$BUNDLETOOL_SHA256  $bundletool" | sha256sum -c - >/dev/null 2>&1; then
  curl -fsSL --retry 3 -o "$bundletool" "$BUNDLETOOL_URL"
  echo "$BUNDLETOOL_SHA256  $bundletool" | sha256sum -c -
fi

manifest="$(java -jar "$bundletool" dump manifest --bundle "$aab")"
grep -q 'package="dev.glassworks.play"' <<< "$manifest" || fail "isn't dev.glassworks.play"
grep -q 'android:targetSdkVersion="36"' <<< "$manifest" || fail "doesn't target API 36"
# At API 36 Android stops calling onBackPressed unless the app opts out; MainActivity's back needs it.
grep -q 'android:enableOnBackInvokedCallback="false"' <<< "$manifest" || fail "lost its onBackPressed opt-out"
permissions="$(grep 'uses-permission' <<< "$manifest" || true)"
for perm in REQUEST_INSTALL_PACKAGES UPDATE_PACKAGES_WITHOUT_USER_ACTION INSTALL_PACKAGES REBOOT WRITE_SECURE_SETTINGS MANAGE_USB READ_LOGS OVERRIDE_WIFI_CONFIG WRITE_SETTINGS; do
  if grep -q "android:name=\"android.permission.$perm\"" <<< "$permissions"; then fail "asks for $perm"; fi
done
if grep -q 'dev.glassworks.update.UpdateInstallReceiver' <<< "$manifest"; then fail "still has the update receiver"; fi

# Listed once: grep -q on unzip's pipe can stop reading early, and pipefail turns unzip's SIGPIPE into a failure.
listing="$(unzip -l "$aab")"
abis="$(jq -r '.abis[]' "$root/frames/generic-android/design/frame.json")"
for a in $abis; do
  grep -q "base/lib/$a/libxul.so" <<< "$listing" || fail "has no $a GeckoView"
done
others="$(sed -n 's|.*base/lib/\([^/]*\)/.*|\1|p' <<< "$listing" | sort -u | grep -vxF -f <(printf '%s\n' "$abis") || true)"
[ -z "$others" ] || fail "carries other ABIs: $others"
# shellcheck disable=SC2086 # one ABI per word
python3 "$here/check_play_natives.py" "$aab" --abis $abis --budgets "$root/frames/generic-android/budgets.json"
# R8 kept every name the Intercom shard's native code reaches by name (its JNI functions, GetMethodID's callbacks).
python3 "$here/check_jni_names.py" "$aab" --native-dir "$root/shards/intercom/native/jni"
# The same for the script engine in Vitro's cards.
python3 "$here/check_jni_names.py" "$aab" --native-dir "$root/engines/engine-vitro-scripts/native/src"

# Shrunk and obfuscated by R8 (#2287): the bundle carries R8's mapping, which Play reads from it to deobfuscate crash
# reports, and Vitro's code stayed in Vitro's classes, as VitroSentinel needs (engine-vitro's consumer-rules.pro).
mapping=BUNDLE-METADATA/com.android.tools.build.obfuscation/proguard.map
grep -q " $mapping\$" <<< "$listing" || fail "has no R8 mapping: built without R8"
map="$(mktemp)"
unzip -p "$aab" "$mapping" > "$map"
python3 "$here/r8-mapping.py" --kept dev.glassworks.engine.vitro "$map" || { rm -f "$map"; fail "R8 moved Vitro's code out of its package"; }
# Glassworks Pocket's own updater (core/src/selfUpdate) is only in the GitHub builds: Play bans an app installing its updates.
if grep -qE '^dev\.glassworks\.pocket\.(PocketUpdates|PocketUpdateCard|PocketUpdateStore|UpdateWork|AndroidUpdateWork)\b' "$map"; then rm -f "$map"; fail "has Glassworks Pocket's updater"; fi
rm -f "$map"
# No string still holds the old name of a class R8 renamed: Class.forName would find nothing, only in this build.
python3 "$here/check_class_names.py" --prefix dev.glassworks "$aab"

if [ -n "$version" ]; then
  code="$(python3 "$here/appversion.py" code "$version")"
  grep -q "android:versionCode=\"$code\"" <<< "$manifest" || fail "isn't versionCode $code"
  grep -q "android:versionName=\"$version\"" <<< "$manifest" || fail "isn't versionName $version"
fi

if $signed; then
  # Signed whole (jarsigner, as Play reads an app bundle), with Glassworks' release key: Play's upload key.
  # Not -strict: the release key's certificate is self-signed, as Android's are, which -strict counts as an error.
  verified="$(jarsigner -verify "$aab")" || fail "jarsigner couldn't read it"
  grep -qx 'jar verified.' <<< "$verified" || fail "isn't signed, or a file in it doesn't match its signature"
  # jarsigner still says "jar verified." when files were added after signing; it warns of them on a line of its own.
  if grep -qi 'unsigned entries' <<< "$verified"; then fail "holds files its signature doesn't cover"; fi
  want="$(tr -d '[:space:]' < "$here/generic-release-cert.sha256")"
  got="$(keytool -printcert -jarfile "$aab" | sed -n -E 's/^[[:space:]]*SHA256: ([0-9A-F:]{95})$/\1/p' | tr -d ':' | tr 'A-F' 'a-f' | sort -u | tr '\n' ' ' | sed 's/ $//')"
  [ "$got" = "$want" ] || fail "signed with certificate ${got:-<none>}, not the release key $want"
fi
echo "ok: $aab, dev.glassworks.play${version:+ $version}, targetSdk 36, ABIs $(tr '\n' ' ' <<< "$abis")$($signed && echo '(release key)')"
