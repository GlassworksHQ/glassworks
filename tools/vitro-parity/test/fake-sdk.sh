#!/usr/bin/env bash
# Linux only. The test links these names into an isolated SDK and PATH.
set -eu
cd "$RUNNER_TEMP"
tool=${0##*/}
echo "$tool $*" >> calls
case "$tool" in
  sdkmanager)
    # As the real one installs: each package's package.xml under the SDK, which sdk-install.sh checks for (#2836).
    [[ "$1" == --install ]]
    shift
    for pkg in "$@"; do
      mkdir -p "$ANDROID_HOME/${pkg//;//}"
      echo '<package/>' > "$ANDROID_HOME/${pkg//;//}/package.xml"
      awk -v p="$pkg" '$1 == p {print "Pkg.Revision=" $2}' tools/vitro-parity/sdk-pins.txt > "$ANDROID_HOME/${pkg//;//}/source.properties"
    done
    ;;
  avdmanager)
    read -r answer
    test "$answer" = no
    mkdir "$ANDROID_AVD_HOME/test.avd"
    printf 'hw.ramSize=512\nvm.heapSize = 16\n' > "$ANDROID_AVD_HOME/test.avd/config.ini"
    ;;
  emulator)
    [[ -f /proc/$$/fd/1 && -f /proc/$$/fd/2 && /proc/$$/fd/0 -ef /dev/null ]] || exit 2
    echo 'emulator starting'
    echo 'Sending adb public key fake-key-material'
    if [[ "$BOOT" == failed ]]; then
      for n in {1..100}; do echo "boot diagnostic $n"; done
      echo 'KVM unavailable' >&2
      exit 3
    fi
    touch started
    # Bound the stand-in's lifetime even if a broken launcher omits cleanup.
    for _ in {1..200}; do
      [[ ! -e stopped ]] || exit 0
      /bin/sleep 0.02
    done
    touch expired
    ;;
  adb)
    [[ "$1 $2" = "-s $ANDROID_SERIAL" ]]
    if [[ "$3 $4" == 'shell getprop' ]]; then
      [[ -e started ]] || exit 1
      if [[ "$BOOT" == stuck || ! -e polled ]]; then
        touch polled
        echo 0
      else
        touch ready
        printf '1\r\n'
      fi
    else
      test -e ready
    fi
    ;;
  node)
    test -e ready
    printf '%s\n' "$EMULATOR_CMD" "$@" > draw
    exit "$DRAW_STATUS"
    ;;
  timeout)
    # Keep the real GNU timeout and its signals, accelerating only the production stop deadline.
    if [[ "$1 $2 $3 $4" == "-k 5s 45s python3" && "$STOP" == stuck ]]; then
      shift 3
      exec /usr/bin/timeout -k 0.2s 0.5s "$@"
    fi
    exec /usr/bin/timeout "$@"
    ;;
  python3)
    echo "$1 $EMULATOR_PORT $ANDROID_SERIAL" > stopped
    if [[ "$STOP" == stuck ]]; then
      trap '' TERM
      exec /bin/sleep 6
    fi
    exit 1  # Cleanup failure must leave the draw status intact.
    ;;
  sleep) /bin/sleep 0.02 ;;
  *) exit 2 ;;
esac
