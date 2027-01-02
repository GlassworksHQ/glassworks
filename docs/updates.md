# Updates and restoring stock software

You can start a Glassworks update from Home Assistant. Whether you need to tap the panel depends on how you installed the app. If you want to [undo an installation](#undoing-and-restoring-stock-software), check the steps for your device first.

## Updating Glassworks from Home Assistant

**Google Play installs** — In Home Assistant, go to **Settings → Updates** and choose **Install**. Google Play opens on the panel. Tap **Update** there. Glassworks checks for stable releases only. Play manages testing tracks, and you don’t need to allow unknown apps.

**APK installs** — The panel checks GitHub Releases after startup and once a day. If it was offline, it tries again when Wi-Fi reconnects. Available updates appear in Home Assistant under **Settings → Updates**.

1. Open **Settings → Updates** in Home Assistant and select the Glassworks update.
2. Click **Install**.
3. The panel downloads the APK over HTTPS, verifies its SHA-256 checksum against the release checksum file and, when available, GitHub's asset digest, and checks that the package ID and signing certificate match the installed app.
4. Once verified, the panel installs the update in place and restarts the app. Your settings, Home Assistant sign-in, and dashboard configuration stay intact.

You can also trigger an update check manually from the **Overview** page of the [Manage page](manage.md) (*Check for updates*) or by calling `homeassistant.update_entity` in Home Assistant.

### Stable and Beta channels

By default, APK installs only offer **Stable** releases. To test upcoming features early, switch **Update channel** to **Beta** on the panel's Device settings page or on the [Manage page](manage.md).

If you switch back from Beta to Stable, Glassworks never downgrades your app—it simply waits until a stable release with a higher version number is published.

## Automatic (silent) updates vs. confirming on screen

For APK installs, check **Silent updates** in Home Assistant or on the **Device** page on the panel or in Manage. It tells you whether Android needs a tap to confirm each update. The Google Play version doesn’t have this sensor.

| Device / setup | Installs silently? | What is needed |
|---|---|---|
| **Full device frames** (installed with Kiln: Aqara S1 Plus, Shelly Wall Display X1i/X2i/XL, SONOFF NSPanel Pro 120 and Gen 2, Dahua VTH5341G-W, lululemon Studio Mirror 1.1) | Yes | Handled automatically by the boot image's root update service. |
| **lululemon Studio Mirror** (installed with Kiln) | Yes | On the Glassworks image, Kiln installs Glassworks as a privileged system app in `/system/priv-app`. On the stock software, Kiln makes Glassworks the device owner. |
| **Generic Android (Android 12 or newer)** | Yes if Glassworks is the [device owner](../frames/generic-android/README.md#device-owner) or qualifies for self-updates | As device owner, Glassworks needs no extra permission. Otherwise, the APK must meet Android’s target SDK requirement and you must allow **Install unknown apps** for Glassworks (*Settings → Apps → Glassworks → Install unknown apps*). Kiln can request this during USB install. Check **Silent updates** to confirm. |
| **Generic Android (Android 6–11)** | Only as device owner | By default, Android asks for a tap on the screen to confirm each update. To enable hands-free updates, make Glassworks the device owner over adb (requires a device with no accounts, such as right after a factory reset). See [Device owner](../frames/generic-android/README.md#device-owner). |

While an update is running, the **Update status** diagnostic sensor shows whether it is installing hands-free (*"Installing 1.2.3 without a tap"*) or waiting for confirmation (*"Installing 1.2.3: waiting for a tap on the screen"*).

> [!NOTE]
> **Upgrading an Aqara S1 Plus from v0.4.0 or older:** Versions up to `0.4.0` had an Android 10 signature-check bug that caused in-app Home Assistant updates to fail with *"the APK is not signed"*. Perform one manual update by plugging the panel into USB, opening [Kiln](https://kiln.glassworks.dev/aqara-s1-plus/set-up) (**Finish setting up**), or running `adb install -r` with the latest APK. Starting with `0.4.1`, all future updates work directly from Home Assistant.
>
> **Panels on v0.4.4 showing no root helper or an "unknown apps" dialog:** S1 Plus panels installed with Kiln right before `0.9.0` received the newer Glassworks boot software alongside the `0.4.4` app, which only recognizes the older service names. Update once over USB with Kiln's [Finish setting up](https://kiln.glassworks.dev/aqara-s1-plus/set-up) or `adb install -r s1-kiosk-<version>.apk` (the 32-bit APK, not `arm64-v8a`)—your settings stay intact, no boot reflash is needed, and future updates install silently from Home Assistant.

## Shard updates

[Shards](design/shards/README.md) from Glassworks, such as Photos and Intercom, update separately from the app. Each one you've installed has its own entity in Home Assistant, such as **Photos update**, and shows up under **Settings → Updates** when there's a new version. Click **Install** there, or update it under **Shards** on the panel or the Manage page. If the shard is on, Glassworks restarts.

Sometimes a new version uses something the installed one doesn't, such as the microphone. Home Assistant then tells you, and you install it under **Shards** instead.

Shards from other authors update on the Manage page. In the Google Play version, shards come with the app and update with it.

## Frame updates (boot software and system images)

In addition to the Glassworks app itself, dedicated frames like the **Aqara S1 Plus** and **lululemon Studio Mirror** have a **Frame update** entity in Home Assistant (and a **Frame version** row on the panel's Device page and Manage page). This tracks the Glassworks-managed system layer—such as the S1 Plus boot-side helper scripts and boot animation, or the Mirror's patched system image.

- **Aqara S1 Plus:** Once the panel's boot image has the frame loader, press **Install** on the **Frame update** card (or on the Device page). The panel downloads the signed frame bundle, checks it, and restarts once to finish. Until then, the card says how to get the loader. Keep the backup `.zip` from your **first** Kiln install, as it holds your original Aqara boot partition.
- **lululemon Studio Mirror:** Frame updates are installed by reflashing the updated image with Kiln over USB.
- **Generic Android tablets and phones:** Your device manufacturer handles Android OS updates, so there is no Frame update entity.

## Switching from a development build to a release

Android only allows in-place updates when the new APK is signed with the same key as the installed app. If you previously installed a local debug build from the command line and want to move to official releases, the app must be replaced once.

On the Aqara S1 Plus, Kiln (**Finish setting up**) and the command-line installer ask you to confirm the switch. On a standard install without adb root, replacing the app resets app settings and requires signing in to Home Assistant again. With adb root, the S1 installer can copy settings. Check the confirmation screen to see whether it can transfer your Home Assistant sign-in and ESPHome encryption key. Be ready to sign in and pair again. Set the camera stream password and pair Music Assistant again if you use them. See [Switching a development build to a release](../frames/aqara-s1-plus/docs/install.md#switching-a-development-build-to-a-release) for full details.

## Undoing and restoring stock software

Keep the backup or restore point made before Glassworks was installed on this device’s current stock firmware. If you restore the device and the manufacturer updates its software, keep the new backup from your next install. Your recovery options depend on your device and installation method. On the [original Mirror](#lululemon-studio-mirror), a full image install permanently replaces lululemon’s software.

**Retiring a wall panel?** Restoring the device and removing its access to Home Assistant are separate steps. After Undo, check the ESPHome integration in Home Assistant and remove this panel’s entry if you no longer use it. Review **Security → Refresh tokens** in your Home Assistant profile for any remaining dashboard sign-in. Only revoke a token if you’re sure it belongs to this panel. [What a Glassworks reset clears and keeps](manage.md#sensitive-actions-and-panel-codes)

### Aqara S1 Plus

To return an Aqara S1 Plus to Aqara’s stock software, open [Kiln’s Undo page](https://kiln.glassworks.dev/aqara-s1-plus/undo) in Chrome or Edge. Use this panel’s original backup for its current stock firmware. Kiln also keeps a copy in the browser unless you clear site data.

> [!WARNING]
> If a factory reset was interrupted, stop before trying Undo again. The panel may still erase itself on its next start. **Keep your settings** won’t cancel a pending reset. We’re working on a fix. Ask for help on [Discord](https://discord.gg/hHpf77fBMj) before you continue.

Choose a restore option.

- **Keep your settings** (the default) restores Aqara’s apps, launcher, keyboard, radio services and original partitions while keeping Wi-Fi. Kiln may disable Glassworks instead of removing it to keep the panel connected. The S1 Plus guide below explains how to remove it completely and reconnect Wi-Fi.
- **Reset to Aqara factory settings:** Does the same when the panel's Android is running, restores your original `boot`, `vbmeta`, and boot splash partitions over USB recovery mode (FEL), verifying each write, and then has the panel erase itself on its next start. It comes back to Aqara's out-of-the-box setup on its own, and this works even if Android no longer starts.

For full step-by-step instructions and command-line undo commands, see [Undo in the Aqara S1 Plus install guide](../frames/aqara-s1-plus/docs/install.md#undo).

### Rockchip panels (Shelly Wall Display, SONOFF NSPanel Pro, Dahua VTH5341G-W)

Open your exact model’s **Undo** page in [Kiln](https://kiln.glassworks.dev). Choose the backup made on this panel before installing Glassworks on its current stock firmware.

On Shelly Wall Display XL, Undo brings back the Shelly launcher and keeps your Wi-Fi and settings. To erase those too, use **Factory reset** in Shelly’s settings after restoring. If Kiln can’t run, see [Restore a Rockchip panel by hand](restore-rockusb.md).

### Generic Android tablets and phones

- **With Kiln:** Plug the tablet in over USB and choose **Undo** in Kiln. Kiln has Glassworks give up its device admin, then removes both the standard and legacy APKs if installed. If the app can't do that, Kiln opens **Device admin apps** on the tablet, tells you what to tap, and goes on by itself. Uninstall the Google Play version separately in Android.
- **Directly on the device:** Search Android's Settings for **Device admin apps** and turn off Glassworks first (Android blocks uninstalling an active device admin). If you set Glassworks as the device owner, release device owner over adb first as described in [Device owner](../frames/generic-android/README.md#device-owner). Once deactivated, uninstall Glassworks like any normal Android app.

### lululemon Studio Mirror

The Mirror has two ways to install Glassworks, and each has its own way back.

Installing the Glassworks image over fastboot replaces lululemon's software for good. The Mirror's bootloader can't read its partitions back, so Kiln can't make a backup to restore later, and it asks you to confirm before it writes anything. The way back is the community [Lemon Glass Panes](https://github.com/git-nimrod/glass-panes) image:

- **After a full install:** Open [Kiln's Mirror page](https://kiln.glassworks.dev/lululemon-mirror) and choose **Install Lemon Glass Panes instead** (Kiln also offers it on the Done screen). Kiln flashes Lemon Glass Panes' own release, with all of its apps and its kiosk app as the home screen, and sets up USB debugging with this browser’s ADB key. Keep any exported copy private. Anyone with that key can connect over ADB ([details](../frames/lululemon-mirror/README.md#returning-to-plain-lemon-glass-panes)).
- **After an app-only install** on a Mirror that already ran Lemon Glass Panes: choose **Undo** in Kiln. It removes Glassworks and brings back your previous launcher.

Going back to lululemon's own software isn't possible after the image install.

**Installing on lululemon’s system** erases app data first. Kiln then saves a restore point for the system files it will change. Keep and use the restore point from your **first** install. A later one may already include Glassworks’ changes.

To go back, choose **Restore the original system** on Kiln's Done screen or open [Kiln's Mirror undo page](https://kiln.glassworks.dev/lululemon-mirror/undo). Kiln checks the restore point before writing it and resets the Mirror's app data again. It can’t read the partitions back afterward, so look for lululemon’s original start screen to confirm the restore ([details](../frames/lululemon-mirror/README.md#keeping-lululemons-system)).
