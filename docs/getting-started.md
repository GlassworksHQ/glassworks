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

- **Android tablet or phone:** Check that it can run 32-bit or 64-bit ARM apps. Open [Kiln on the device](https://kiln.glassworks.dev/android/tablet). Choose the standard build for Android 8 or newer, or the legacy build for Android 6 or 7. The legacy browser stays on a fixed version and only opens your Home Assistant site.
- **Dedicated panel:** [Match the exact model](https://www.glassworks.dev/frames) and read its install and recovery steps first.
  - Use **Chrome or Edge** on Windows, macOS, or Linux. Firefox and Safari can’t connect to the panel over USB. On Windows, check drivers first. On Linux, follow the model’s USB permission instructions and reconnect the panel.
  - Plug a data cable directly into the computer. Avoid hubs and charge-only cables.
  - **Shelly Wall Display:** The [X1i](../frames/shelly-wall-display-x1i/README.md), [X2i](../frames/shelly-wall-display-x2i/README.md) and [XL](../frames/shelly-wall-display-xl/README.md) use a USB-C to USB-A cable. For X2i firmware 2.8.6 or later, or if Android won’t start, you’ll also need a 220 kΩ resistor. Read the X2i instructions first.
  - **Aqara S1 Plus:** Check the [model and region](../frames/aqara-s1-plus/README.md). You’ll need a small screwdriver to remove the back cover and reach the recovery button.
- **For every device:**
  - A trusted network where the panel can reach **Home Assistant**. For ESPHome, Home Assistant also needs to reach the panel on port `6053`. Guest Wi-Fi can block these connections. We recommend Home Assistant **2026.11 or newer** for automatic ESPHome encryption.
  - About **1–10 minutes** (about a minute on an Android tablet; around 10 minutes on a locked wall panel)

## 1. Install Glassworks with Kiln

**[Kiln](https://kiln.glassworks.dev)** guides you through installation in your browser. If Kiln saves a backup there, download a copy before clearing browser data. Device reports are optional. They are private to the maintainers and the coding agents that help them, and you see everything before you send it.

1. For a USB install, open [Kiln on your computer](https://kiln.glassworks.dev) and choose your device. For a direct download, open [Kiln on your tablet or phone](https://kiln.glassworks.dev/android/tablet).
2. Follow the on-screen instructions for your hardware:
   - **Android tablets and phones:** Open the downloaded app file (APK). If Android asks, allow installation from this browser. Tap **Install**. On Android 8 or newer, you can also use [Obtainium](../frames/generic-android/README.md#install-with-obtainium-android-8-no-computer) or [Kiln over USB](https://kiln.glassworks.dev/android). USB setup can grant permissions and set Glassworks as your home screen. For Android 6 or 7 over USB, [choose the legacy APK from your computer](../frames/generic-android/README.md#install).
   - On **dedicated wall panels** (like the **Aqara S1 Plus** or **Shelly Wall Display XL**), connect over USB in Chrome or Edge. On the Aqara S1 Plus, Kiln first boots a temporary installer in RAM, backs up your panel's original partitions, patches the boot image, and verifies every write by reading it back. See the [Aqara S1 Plus install guide](../frames/aqara-s1-plus/docs/install.md) for OS-specific USB setup and troubleshooting.
3. If you downloaded the app directly, open Glassworks and go to [first-boot setup](#2-finish-first-boot-setup). For USB installs, follow Kiln’s prompts for language, time zone, Wi-Fi and Home Assistant. On the S1 Plus, leave the radio off if you don’t need it yet.
4. **Download and save your backup** on the final screen if Kiln created one. On dedicated wall panels (like the Aqara S1 Plus or Shelly Wall Display XL), keep the `.zip` archive taken before Glassworks was installed on your panel's current stock firmware (usually your first install)—it lets you undo the install at any time.

Enjoying Glassworks? [Star it on GitHub](https://github.com/GlassworksHQ/glassworks) to help others find it.

## 2. Finish first-boot setup

When you open Glassworks on a phone or tablet with Android 8 or newer that nobody has set up yet, it asks how you’ll use it. Choose **Wall panel** for ESPHome, voice and sensors. A tablet set up over USB can skip this question. **Pocket** opens your dashboards in an app, starts with Vitro (beta) and skips ESPHome. You can switch later: **Use as Glassworks Pocket** is on the device’s own page in the wall panel’s settings, and **Use as a wall panel** is in Pocket’s. Dedicated wall panels have no such row. The rest of this guide covers **Wall panel**.

If you skipped Wi-Fi or Home Assistant sign-in in Kiln—or installed the app directly on an Android tablet—Glassworks opens a guided setup screen on the panel itself.

### Connect to Wi-Fi

Already online? Go to [Sign in to Home Assistant](#sign-in-to-home-assistant). Otherwise, choose a network on the touchscreen. On some devices this opens Android’s Wi-Fi settings. You can also connect over USB, Bluetooth or the panel’s temporary Wi-Fi.

- **During Kiln setup** over USB (the fastest option).
- **Over Bluetooth (Improv)** from Home Assistant or a phone, after approving the prompt on the panel's screen.
- **From a phone or laptop:** Tap **Use your phone instead** and join the panel’s temporary Wi-Fi. Open the setup address shown on the panel, pair with the six-digit code and choose your home network. The temporary Wi-Fi closes when you send the details. Rejoin your usual network, open the panel’s new setup address and pair again with a fresh code. [Setup Wi-Fi details](manage.md#set-up-over-the-network)

### Sign in to Home Assistant

If the panel finds several Home Assistant servers, choose yours. If it finds none, choose **Type its address**. Enter the full server address, including `https://` if you use it and any port you normally include. Leave off the dashboard path.

Choose where to sign in.

- **On the touchscreen**, tap **Sign in on this panel instead**.
- **With a phone**, scan the sign-in QR code. Check the Home Assistant address before signing in.
- **With a laptop**, use Kiln during installation or open `http://<panel-ip>:8099/setup` on your trusted network. Replace `<panel-ip>` with the panel’s address. Pair with the six-digit code. If pairing has closed, open **Settings → Security → Allow setup over the network** on the panel. [Set up over the network](manage.md#set-up-over-the-network)

For QR or Kiln sign-in, your browser must reach both Home Assistant and the panel. The panel’s sign-in link uses its local IPv4 address and port `8099`.

If you use HTTPS, the panel and your sign-in browser must each trust your Home Assistant certificate. If a reverse proxy serves Home Assistant only under a path like `/ha`, setup can’t use that address. Use an address that serves Home Assistant at the root.

### Adopt the panel in Home Assistant

Once the panel is on your network, Home Assistant discovers it automatically over mDNS.

1. Open Home Assistant and go to **Settings → Devices & services**.
2. Look for the discovered **ESPHome** device (for example, **Aqara S1 Plus** or **Pixel Tablet**) and click **Add**.
3. On Home Assistant 2026.11 and newer, encryption is provisioned automatically—you never need to copy or manage an encryption key.

If discovery doesn’t work, including across VLANs, choose **Add integration → ESPHome**. Enter the **panel’s** IP address and port `6053`. On the panel’s **Add it** step, open **More** to find the address.

## 3. Pick your dashboard

By default, Glassworks loads your default Home Assistant dashboard and hides the Home Assistant header and sidebar so the view fills the screen cleanly. A subview keeps its header, with the back arrow and title, so you can always get back to your dashboard.

To display a specific dashboard:

- **During setup:** After sign-in, choose how to display your dashboard if asked. **Browser** opens the Home Assistant page. **Vitro (beta)** draws supported cards directly on Android. Pick a dashboard by name or leave **Default** to follow this account’s Home Assistant default.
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
