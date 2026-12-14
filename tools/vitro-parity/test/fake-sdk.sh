#!/usr/bin/env bash
# Linux only. The test links these names into an isolated SDK and PATH.
set -eu
cd "$RUNNER_TEMP"
tool=${0##*/}
echo "$tool $*" >> calls
case "$tool" in
  sdkmanager) ;;
  avdmanager)
    read -r answer
    test "$answer" = no
    mkdir "$ANDROID_AVD_HOME/test.avd"
    printf 'hw.ramSize=512\nvm.heapSize = 16\n' > "$ANDROID_AVD_HOME/test.avd/config.ini"
    ;;
  emulator)
    [[ -f /proc/$$/fd/1 && -f /proc/$$/fd/2 && /proc/$$/fd/0 -ef /dev/null ]] || exit 2
    [[ "$BOOT" != failed ]] || exit 3
    touch started
    # Bound the stand-in's lifetime even if a broken launcher omits cleanup.
    for i in {1..200}; do
      [[ ! -e stopped ]] || exit 0
      /bin/sleep 0.02
    done
    ;;
  adb)
    [[ "$1 $2" = "-s $ANDROID_SERIAL" ]]
    if [[ "$3 $4" == 'shell getprop' ]]; then
      [[ -e started ]] || exit 1
      if [[ ! -e polled ]]; then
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
  python3)
    echo "$1 $EMULATOR_PORT $ANDROID_SERIAL" > stopped
    exit 1  # Cleanup failure must leave the draw status intact.
    ;;
  sleep) /bin/sleep 0.02 ;;
  *) exit 2 ;;
esac
