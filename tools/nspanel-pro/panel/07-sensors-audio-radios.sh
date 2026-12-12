# Runs ON the panel, sent by recon.sh / recon.ps1 as `adb shell sh` on stdin. Read-only: no writes, no setprop.
exec 2>&1
echo "=== sensors ==="
dumpsys sensorservice
echo "=== audio ==="
dumpsys media.audio_flinger | head -n 120
echo "=== camera service (expect none) ==="
dumpsys media.camera | head -n 30
echo "=== bluetooth ==="
dumpsys bluetooth_manager | head -n 120
echo "=== wifi (driver + state only) ==="
dumpsys wifi | grep -E "Wi-Fi is|SupplicantState|interface" | head -n 20
