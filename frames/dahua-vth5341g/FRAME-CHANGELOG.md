# Dahua VTH5341G-W frame changelog

The Dahua VTH5341G-W's frame version covers the parts of the panel Glassworks owns outside the app: the shared frame
agent, reversible in-RAM debloat and ART heap tuning, `lamydriver.ko` unload and GPIO exports, Android 8.1 static
runtime resource overlays (`hotspot-name` and `boot-strings`), Network ADB support, DMC/GPU/CPU and Wi-Fi power-save
tuning, clean Magisk shutdown, and the 1024×600 boot animation. It counts separately from the app's version
([CHANGELOG.md](CHANGELOG.md)). A release is tagged `frames/dahua-vth5341g/v<version>` and carries a hybrid-signed frame
bundle ([docs/releasing.md](../../docs/releasing.md)).

## [Unreleased]

## [1.0.1] - 2026-12-30

**The panel no longer restarts by itself when Glassworks stops or updates while the screen is off.**

- With the screen off, stopping or updating the app could let the panel fall asleep, and it crashed on the way and restarted. The panel now stays awake underneath, so it keeps running. The screen still turns off as before.

## [1.0.0] - 2026-12-27

**First signed beta frame bundle for the Dahua VTH5341G-W.**

Carries the shared frame agent, reversible in-RAM Magisk debloat of all 22 stock Dahua/VTH/Lamy apps and 8 native
daemons, `lamydriver.ko` unload + standard `/sys/class/gpio` export (`0600` app-owned outputs), Android 8.1 static
boot/hotspot RRO overlays, Network ADB with Android 8.1 key approval, DMC/GPU/CPU + ART heap + Wi-Fi power-save tuning,
clean Magisk shutdown, and the 1024×600 Glassworks boot animation, signed with both Ed25519 and SLH-DSA-SHA2-128s and
verified by `glassworks_verify` in the boot image before loading.
