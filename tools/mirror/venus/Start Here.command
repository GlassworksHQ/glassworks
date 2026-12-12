#!/bin/zsh
set -eu
cd "$(dirname "$0")"
export PATH="$PATH:$HOME/Library/Android/sdk/platform-tools:/opt/homebrew/bin:/usr/local/bin"
umask 077
echo "Mirror Venus test kit (experimental)"
echo "1  Back up the connected Mirror and prepare both sparse files"
echo "2  Open the flasher and the existing backup folder"
echo "3  Verify the installation over ADB"
echo "4  Verify a rollback over ADB"
echo "Return to quit"
read -r 'action?Choose 1–4 > '
case "$action" in
  1)
    echo "Connect only the Glass Panes Mirror. This step reads the device and writes local files."
    stock=()
    if [[ -d firmware ]]; then stock=(--stock-dir firmware); fi
    python3 make-patch.py --from-device "${stock[@]}"
    [[ -f out/venus-manifest.json ]] || exit 0
    echo "Keep the entire out folder. Check that you can reach fastboot with the hardware button."
    echo "When ready, run adb reboot bootloader in Terminal and select the Mirror in Chrome."
    ;;
  2)
    [[ -f out/venus-manifest.json ]] || { echo "No completed backup in out. Stop here."; exit 1; }
    ;;
  3) exec python3 make-patch.py --verify ;;
  4) exec python3 make-patch.py --verify-restore ;;
  *) exit 0 ;;
esac
open "$PWD/out"
open -a "Google Chrome" "$PWD/flash.html"
