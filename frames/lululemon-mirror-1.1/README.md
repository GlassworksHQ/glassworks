# lululemon Studio Mirror 1.1

**Research only. There is no Glassworks installer for the NXP Mirror.** The
[original Mirror installer](../lululemon-mirror/README.md) targets Qualcomm MSM8916 hardware.
Using its images on this board could leave the Mirror unable to boot.

We're investigating whether an owner can keep the original Android 10 software, run
[Glassworks for generic Android](../generic-android/README.md) as the home screen and return to
the stock launcher. The supplied boot image identifies the device as `mirror_v1_1` and advertises
Android API 29 and ARM64. Those match the modern app's requirements. We haven't run it on a Mirror 1.1.

## Read the firmware

The [experimental extractor](tools/README.md) runs locally in desktop Chrome or Edge. Start
with the Mirror powered on normally. The browser uses WebUSB and asks Android for permission.
If Android blocks the read, stop there. An existing raw backup also works. The Mac reader
requires a Mirror already visible as an unmounted USB disk.

## What we know

Community reports describe an NXP i.MX8M Mini, 2 GiB of RAM and a portrait 1080p display without
touch input. The catalog illustration uses the original Mirror's approximate dimensions and a
sample dashboard. Screen size and Studio branding alone [can't identify the board](../lululemon-mirror/research/revisions.md).

The [stock system image](research/stock-android.md) includes Settings, Package Installer and
Android's Home app chooser. Its first-run app marks setup complete and exits. **Keep the Mirror
as it is.** We found no evidence that a factory reset would offer an enrollment screen. The
next check is whether an owner can reach Settings from the normal Mirror interface.

## Credits

- [John Aselton](https://github.com/jaselton/mirror-imx8-research) documented the original controller, independent backup checks and the limits of his temporary Android trials.
- [jmurzy](https://github.com/jmurzy/mirror1.1) documented a USB backup and a working Debian kiosk on a Mirror 1.1.
- [LemonadeMirror by ikiiftekhar2](https://github.com/ikiiftekhar2/lemonademirror) documented the hardware and tested Linux on the original board.

## Research notes

- [Can Glassworks run on the original Android 10 installation?](research/hardware.md) covers the boot image, fresh user data, recovery evidence and the next checks.
- [What runs on first boot?](research/stock-android.md) compares both slots and identifies the setup, installation and Home components.
