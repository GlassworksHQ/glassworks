---
topic: android
evidence: read
---

# What runs on first boot on the Mirror 1.1?

**Status (2026-12-12): read from one stock system image, untested on hardware.** Android's
Settings, package installer and Home chooser are present. The first-run app completes setup
without asking the user anything. A factory reset would risk the owner's setup with no evidence
that it would offer a way to install Glassworks.

## What ships on the Mirror

The owner supplied `super.img.gz`. The system's `/system/build.prop` lines 14, 24, 29–30 and 44
match the [boot image](hardware.md) on model (`mirror_v1_1`), Android 10, API 29, patch level
2020-08-05 and ARM64 as the first ABI. The image doesn't tell us the active slot, the current
Home selection or which app updates are installed in user data.

**Verified offline.** The gzip checksum passed and the expanded file is exactly 7 GiB
(7,516,192,768 bytes). Both geometry copies agree. All three primary and three backup metadata
records passed their header and table checksum checks and gave the same six ext4 partition ranges.
The metadata record count is separate from the number of Android slots.

| Partition | Slot A start in bytes | Slot B start in bytes | Bytes per slot | APKs per slot |
|---|---:|---:|---:|---:|
| System | 1,048,576 | 845,152,256 | 843,694,080 | 47 |
| Product | 2,385,510,400 | 2,654,994,432 | 268,910,592 | 14 |
| Vendor | 1,689,255,936 | 2,037,383,168 | 347,512,832 | 7 |

System and vendor matched byte for byte across slots. Product differed only within the last
64 bytes. All 14 product APKs matched across slots. The counts cover APKs under `app` and
`priv-app` on each partition, excluding overlays, APEX contents and user-installed applications.

## Setup, installation and Home

**Read from APKs.** Among those 68 APKs per slot, only `com.android.provision` declares the
`SETUP_WIZARD` category. In `Provision.apk`, `DefaultActivity.onCreate` sets
`DEVICE_PROVISIONED` and `USER_SETUP_COMPLETE` to 1, disables its own activity and finishes.
The method has no interactive step. Android's [device management documentation](https://source.android.com/docs/devices/admin/provision)
explains why the timing matters for enrollment. The vendor's own account setup is a separate flow.

| Component | Evidence in the APK manifest | What it tells us |
|---|---|---|
| Product · Provision | `DefaultActivity`, line 28 | Claims Home and Setup Wizard. The behavior above comes from `classes.dex`, method offset `0x204`. |
| Product · Settings | `SettingsHomepageActivity`, line 127, and launcher alias, line 142 | The settings UI ships. The Developer Options activity starts disabled in the manifest (line 2309). Its runtime state is unknown. |
| System · ManagedProvisioning | `PreProvisioningActivity`, line 99 | Handles the managed-device provisioning action. Its presence alone doesn't give the owner an enrollment screen. |
| System · PackageInstaller | `InstallStart`, line 45 | Handles Android's install request. The image cannot demonstrate that an owner can initiate or approve a request. |
| System · PermissionController | `HomeSettingsActivity`, line 224 | Handles Android's Home settings action. This is a separate app from Package Installer. |
| Vendor · com.mirror.launcher | `SplashActivity`, line 68 | Declares Home and Launcher. The other Home handlers we found are for setup, fallback or encryption. |

The vendor image also includes `com.mirror.watchdog`. Its presence alone doesn't establish
whether a different Home app would stay in front. The device advertises a microphone, audio
output, front camera, Bluetooth LE, Wi-Fi and device administration in `/etc/permissions` on
vendor. Glassworks still needs a real test of each capability.

## Reproduce the check

Read-only on the supplied archive, using Python 3.11.3, debugfs 1.47.4 and Android SDK Build
Tools 36.0.0. We read the [Android logical partition metadata](https://android.googlesource.com/platform/system/core/+/refs/tags/android-10.0.0_r1/fs_mgr/liblp/include/liblp/metadata_format.h)
and streamed the six extents into private temporary files. Each partition in this image had
one linear extent. Always derive ranges from the actual image. Other builds may differ.

For a short repeat of the first-run check, use an empty private directory outside the repository
with the extracted logical image `product_a.img`. Only the local APK copy is written.

```sh
umask 077
debugfs -R 'dump /priv-app/Provision/Provision.apk Provision.apk' product_a.img
aapt2 dump xmltree --file AndroidManifest.xml Provision.apk
dexdump -d Provision.apk | sed -n '/DefaultActivity.onCreate:/,/return-void/p'
```

We repeated the manifest check for each app under `/system/app` and `/system/priv-app` in
system, and `/app` and `/priv-app` in product and vendor. Keep firmware, APKs and raw logs private.

## Next check on a stock unit

Leave the current setup intact. Check whether the stock interface offers Android Settings or a
normal USB approval prompt that the owner can accept. If an ordinary install is available, test
the generic ARM64 app, Home selection after a cold boot and return to the original launcher.
The system image cannot establish any of those outcomes.
