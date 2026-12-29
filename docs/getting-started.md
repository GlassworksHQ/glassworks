# Getting started with Glassworks

> [!TIP]
> **Looking for your device?** Browse interactive 3D hardware guides at **[glassworks.dev/frames](https://www.glassworks.dev/frames)** or open the browser installer at **[kiln.glassworks.dev](https://kiln.glassworks.dev)**.

Glassworks turns a wall panel or Android tablet into a dedicated, local Home Assistant device. Once installed, your panel boots straight into your Home Assistant dashboard full screen and appears in Home Assistant as a single ESPHome device—giving you screen controls, sensors, voice control, timers, synced Music Assistant playback, notifications, and (on supported hardware) a Zigbee or Thread radio.

Everything runs on your local network. There is no custom Home Assistant integration to install, no cloud service, and no Glassworks account to create.

## Supported devices

Glassworks supports dedicated wall panels as well as standard Android tablets. Here's every supported device and its status:

<p align="center">
  <a href="https://www.glassworks.dev/frames">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/frames/catalog-on-dark.svg">
      <img alt="Every Glassworks frame and its status, from glassworks.dev/frames" src="https://www.glassworks.dev/frames/catalog-on-light.svg" width="760">
    </picture>
  </a>
</p>

Open [glassworks.dev/frames](https://www.glassworks.dev/frames) to find your device's guide, with interactive 3D previews. The list is built from the device definitions each time the site updates, so it never falls behind.

## What you need

- **Android tablets and phones (Android 6+):** No computer or USB cable needed. Install directly on your device with **[Kiln's on-device download](https://kiln.glassworks.dev/android/tablet)** or **[Obtainium](../frames/generic-android/README.md#install-with-obtainium-android-8-no-computer)** (Android 8+). *(You can also plug into desktop Chrome or Edge at [kiln.glassworks.dev/android](https://kiln.glassworks.dev/android) if you want Kiln to grant permissions and set Glassworks as your home screen automatically over USB.)*
- **Dedicated wall panels (Aqara S1 Plus, Shelly Wall Display XL and X1i, lululemon Studio Mirror, SONOFF NSPanel Pro 120 and Gen 2):**
  - A **USB data cable** plugged directly into your computer (avoid USB hubs and charge-only cables)
  - **Google Chrome or Microsoft Edge** on Windows, macOS, or Linux (Kiln uses WebUSB, which Firefox and Safari do not support)
  - On the **Aqara S1 Plus**, a small screwdriver to open the back cover once and reach the recovery button on the circuit board
- **For every device:**
  - **Home Assistant** on the same local network (**2026.11 or newer** is recommended so Home Assistant sets up ESPHome encryption automatically)
  - About **1–10 minutes** (about a minute on an Android tablet; around 10 minutes on a locked wall panel)

## 1. Install Glassworks with Kiln

**[Kiln](https://kiln.glassworks.dev)** is the Glassworks web installer. It runs entirely inside your browser—nothing is uploaded to a server—and walks you through the installation step by step.

1. Open [kiln.glassworks.dev](https://kiln.glassworks.dev) and choose your device (use Chrome or Edge on a computer for USB wall-panel installs, or open [kiln.glassworks.dev/android/tablet](https://kiln.glassworks.dev/android/tablet) directly on an Android tablet or phone).
2. Follow the on-screen instructions for your hardware:
   - On **Android tablets and phones (Generic Android)**, either download and install the APK directly on your device with [Kiln's on-device download](https://kiln.glassworks.dev/android/tablet) or [Obtainium](../frames/generic-android/README.md#install-with-obtainium-android-8-no-computer) (no computer required), or connect over USB debugging at [kiln.glassworks.dev/android](https://kiln.glassworks.dev/android) so Kiln installs the app, grants permissions, and sets it as your home screen automatically. See the [Generic Android guide](../frames/generic-android/README.md#install) for details.
   - On **dedicated wall panels** (like the **Aqara S1 Plus** or **Shelly Wall Display XL**), connect over USB in Chrome or Edge. On the Aqara S1 Plus, Kiln first boots a temporary installer in RAM, backs up your panel's original partitions, patches the boot image, and verifies every write by reading it back. See the [Aqara S1 Plus install guide](../frames/aqara-s1-plus/docs/install.md) for OS-specific USB setup and troubleshooting.
3. Complete the setup prompts in Kiln to configure your language, time zone, Wi-Fi, Home Assistant sign-in, and (on the S1 Plus) your radio role.
4. **Download and save your backup** on the final screen if Kiln created one. On dedicated wall panels (like the Aqara S1 Plus or Shelly Wall Display XL), keep the `.zip` archive taken before Glassworks was installed on your panel's current stock firmware (usually your first install)—it lets you undo the install at any time.

Enjoying Glassworks? [Star it on GitHub](https://github.com/GlassworksHQ/glassworks) to help others find it.

## 2. Finish first-boot setup

The first time you open Glassworks on an Android 8+ phone or tablet, it may ask how you’ll use it. Choose **Wall panel** for the steps below, including ESPHome, voice and sensors. **Pocket** opens your dashboards as an ordinary app and doesn’t add an ESPHome device.

If you skipped Wi-Fi or Home Assistant sign-in in Kiln—or installed the app directly on an Android tablet—Glassworks opens a guided setup screen on the panel itself.

### Connect to Wi-Fi

You can connect the panel to Wi-Fi in any of three ways:

- **During Kiln setup** over USB (the fastest option).
- **Over Bluetooth (Improv)** from Home Assistant or a phone, after approving the prompt on the panel's screen.
- **From your phone using the panel's setup Wi-Fi.** Tap **Use your phone instead** (or wait 3 minutes with no network connection), scan the QR code on the panel to join its temporary Wi-Fi network, and open the setup address (`http://<panel>:8099/setup`) to enter your home Wi-Fi credentials.

### Sign in to Home Assistant

Rather than typing a password on a wall screen, Glassworks signs in with a QR code:

1. Confirm the Home Assistant address found on your network (or enter it manually).
2. Scan the QR code on the panel with your phone and sign in to Home Assistant as usual.
3. The panel receives its dashboard sign-in automatically and moves to the next step.

You can also complete setup from a laptop on the same network at `http://<panel>:8099/setup` by pairing with a 6-digit code shown on the panel. See [Set up over the network](manage.md#set-up-over-the-network) for details.

### Adopt the panel in Home Assistant

Once the panel is on your network, Home Assistant discovers it automatically over mDNS.

1. Open Home Assistant and go to **Settings → Devices & services**.
2. Look for the discovered **ESPHome** device (for example, **Aqara S1 Plus** or **Pixel Tablet**) and click **Add**.
3. On Home Assistant 2026.11 and newer, encryption is provisioned automatically—you never need to copy or manage an encryption key.

If your panel is on a separate VLAN where mDNS does not reach Home Assistant, click **Add integration → ESPHome**, enter the panel's IP address, and use port `6053`.

## 3. Pick your dashboard

By default, Glassworks loads your default Home Assistant dashboard and hides the Home Assistant header and sidebar so the view fills the screen cleanly. A subview keeps its header, with the back arrow and title, so you can always get back to your dashboard.

To display a specific dashboard:

- **During setup:** After you sign in to Home Assistant in Kiln or on the panel's `/setup` page, pick a dashboard from the **Dashboard** dropdown whenever your Home Assistant has custom dashboards.
- **In Home Assistant:** Open the panel's ESPHome device page and use the **Dashboard** select entity (enabled by default). For an arbitrary URL, expand the disabled entities and enable **Dashboard URL**.
- **On the panel or Manage page:** Open the hidden settings menu on the panel by **tapping the top-left corner five times**, or open the [Manage page](manage.md) at `http://<panel>:8099/` from your browser, go to **Home Assistant & dashboard**, and choose **Dashboard**.

## Where to go next

Once your dashboard is up and running, explore what else your panel can do:

- **[The Manage page](manage.md)** — Check panel health, adjust settings, view logs, and manage multiple panels from your browser.
- **[Voice and timers](voice-and-timers.md)** — Set up on-device wake words for Home Assistant Assist, on-screen voice timers, and spoken announcements.
- **[Music Assistant (Sendspin)](sendspin.md)** — Stream synchronized multi-room audio straight to your panel from Music Assistant.
- **[Notifications](notifications.md)** — Display rich alerts with camera snapshots, action buttons, chimes, or full-screen doorbell views.
- **[ESPHome entities](esphome.md)** — Browse every sensor, switch, and control your panel exposes to Home Assistant.
- **[Blueprints](blueprints.md)** — Import ready-made Home Assistant automations for night mode, doorbells, interactive prompts, and motion lighting.
- **[Using the Zigbee/Thread radio](../frames/aqara-s1-plus/docs/radio-guide.md)** — Turn the Aqara S1 Plus radio into a ZHA coordinator, Zigbee2MQTT coordinator, Thread border router, or network repeater.
- **[Updates and restoring stock software](updates.md)** — Keep Glassworks updated through Home Assistant and learn how to revert to stock firmware.
- **[Clarity performance grades](clarity.md)** — Understand what each Clarity grade means and how devices compare on real Home Assistant dashboards.
