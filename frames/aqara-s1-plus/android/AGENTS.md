# Agent guide: S1 kiosk app (`frames/aqara-s1-plus/android`)

- **Never change `wm density`** on the panel—it breaks GeckoView's surface until reboot. Use app `zoom`.
- **No root:** reach root services only via properties/init (`setprop`) after checking `sys.s1kiosk.*` capability properties, and stay functional without the patched boot image.
- **Start-path baseline profile:** list any new package that runs at every start in its module's `src/main/baseline-prof.txt`.
- **Vendor interference:** Aqara daemons (`ha_master`, system manager DND) fight the kiosk—check [`../research/debloat.md`](../research/debloat.md) and [`../research/screen-policy.md`](../research/screen-policy.md) first.
- **Shared dev panel:** don't uninstall the release-signed app (wipes HA key/sign-in); push `test-build/<name>` for release-signed in-place updates. Never export `ANDROID_SERIAL` before `fastboot`.
