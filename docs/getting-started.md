# Getting started with Glassworks

Glassworks turns an Android tablet or phone into a dedicated, local Home Assistant display. Once installed, it boots straight into your Home Assistant dashboard, full screen, and appears in Home Assistant as a single ESPHome device that gives you screen control, voice, notifications, music and more.

Everything runs on your local network. There is no custom Home Assistant integration to install, no cloud service, and no Glassworks account to create.

## Supported devices

Glassworks runs on Android 10 or newer. The devices that have been tried, and what each needs, are listed in [frames/README.md](../frames/README.md): the Google Pixel Tablet, the Samsung Galaxy Tab A 10.1 (2016) on LineageOS, and any other tablet or phone that runs the [Generic Android app](../frames/generic-android/README.md).

## What you need

- An Android tablet or phone on **Android 10 or newer**.
- Either a computer with [adb](https://developer.android.com/tools/adb) and a USB cable (with USB debugging turned on in the device's developer options), or [Obtainium](https://obtainium.imranr.dev/) on the device itself.
- **Home Assistant** on the same local network. Version **2026.11 or newer** is recommended, so that Home Assistant sets up ESPHome encryption automatically.
- A few minutes.

## 1. Install Glassworks

Download the newest `generic-android-v*` release from [GitHub Releases](https://github.com/GlassworksHQ/glassworks/releases). Each release has one APK per architecture, named like `glassworks-generic-android-arm64-v8a-<version>.apk`; most devices from the last several years need `arm64-v8a`, older 32-bit devices need `armeabi-v7a`. Install it from your computer:

```sh
adb install -r glassworks-generic-android-arm64-v8a-<version>.apk
```

Or add Glassworks to Obtainium with the link in the [Generic Android guide](../frames/generic-android/README.md), which also installs later versions for you. Then open Glassworks on the device. The Generic Android guide lists the Android permissions and roles it asks for.

## 2. Connect it to Home Assistant

Glassworks has no setup screens to type into on the panel. You finish setup from a phone or laptop on the same network:

1. **Network.** If the panel has no network, it says so and shows a button that opens Android's Wi-Fi settings.
2. **Open Manage.** A panel with a network and no dashboard shows **Set up this panel** and an address such as `http://192.168.1.50:8099`. Open that address in a browser on another device.
3. **Sign in with the panel's code.** Click **Show a code on the panel** and type the 6-digit code that appears on the panel's screen. The code works once and expires after 5 minutes.
4. **Connect Home Assistant.** Open **Home Assistant & dashboard**. The panel looks for Home Assistant on its own and fills in the address (for example `http://homeassistant.local:8123`); correct it if needed. Then, in Home Assistant, open your profile, go to **Security**, create a **long-lived access token**, and paste it into **Home Assistant access token**. The panel then shows your dashboard.

More about this page, including how the code and sessions work, is in [The Manage page](manage.md#set-up-over-the-network).

## 3. Add the panel in Home Assistant

Once the panel is on your network, Home Assistant discovers it automatically over mDNS.

1. Open Home Assistant and go to **Settings -> Devices & services**.
2. Look for the discovered **ESPHome** device (for example **Pixel Tablet**) and click **Add**.
3. On Home Assistant 2026.11 and newer, encryption is provisioned automatically. You never need to copy or manage an encryption key.

If your panel is on a separate VLAN where mDNS does not reach Home Assistant, click **Add integration -> ESPHome**, enter the panel's IP address, and use port `6053`.

## 4. Pick your dashboard

By default, Glassworks loads your default Home Assistant dashboard and hides the Home Assistant header and sidebar, so the view fills the screen. A subview keeps its header, with the back arrow and title, so you can always get back to your dashboard.

To show a specific dashboard:

- **On the Manage page:** open **Home Assistant & dashboard** and choose from the **Dashboard** list whenever your Home Assistant has custom dashboards.
- **In Home Assistant:** open the panel's ESPHome device page and use the **Dashboard** select entity (enabled by default). For an arbitrary URL, expand the disabled entities and enable **Dashboard URL**.
- **On the panel:** open the hidden settings menu by **tapping the top-left corner five times**.

## Where to go next

- **[The Manage page](manage.md)** - Check panel health, adjust settings, view logs, and manage several panels from your browser.
- **[Voice and timers](voice-and-timers.md)** - On-device wake words for Home Assistant Assist, on-screen voice timers, and spoken announcements.
- **[Music Assistant (Sendspin)](sendspin.md)** - Synchronized multi-room audio on your panel.
- **[Notifications](notifications.md)** - Rich alerts with camera snapshots, action buttons, chimes, or full-screen doorbell views.
- **[ESPHome entities](esphome.md)** - Every sensor, switch, and control your panel exposes to Home Assistant.
- **[Blueprints](blueprints.md)** - Ready-made Home Assistant automations for doorbells, interactive prompts, and motion lighting.
- **[Updating and removing Glassworks](updates.md)** - Installing a newer version, and uninstalling.
- **[Clarity performance grades](clarity.md)** - What each Clarity grade means and how devices compare on real Home Assistant dashboards.