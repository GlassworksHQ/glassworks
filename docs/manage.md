# The Manage page

Every Glassworks panel serves a built-in **Manage** web interface at `http://<panel-ip>:8099/` once set up. The easiest way to open it is clicking **Visit** on your panel's ESPHome device page in Home Assistant, or typing the panel's local IP address directly (for example, `http://192.0.2.40:8099/`).

Because Manage is part of Glassworks Core, every supported device has the exact same interface. You can check panel health, adjust every setting, review logs, download diagnostics, and even manage or copy settings across all the Glassworks panels in your house from a single browser tab.

> [!NOTE]
> Always open Manage using the panel's IP address (or Android hostname). Custom router DNS aliases like `panel.lan` or trailing dots are rejected to protect against DNS rebinding attacks.

## What's on it

| Page | What you can see and do |
|---|---|
| **Overview** | App version, uptime, Home Assistant status, Wi-Fi status, web engine and memory use, and every pane with its live state. Quick actions: **Reload dashboard**, **Restart app** and, where the device allows it, **Reboot**. |
| **All panels** | Every Glassworks panel in your Home Assistant in one place, a jump into any panel's Manage page without signing in again, and copying settings from one panel to another ([details below](#other-panels-through-home-assistant)). |
| **Home Assistant & dashboard** | The Home Assistant address and access token, the dashboard, and how it fills the screen. |
| **Screen** | Brightness, orientation and when the screen is on. |
| **Device** | Hardware details that do not belong to a single pane. |
| **Panes** | Each pane's own settings, such as voice, Music Assistant, notifications, video and the camera. |
| **Log** | A rolling 7-day log kept across reboots. Filter by warnings or errors, search by keyword, or click **Download diagnostics** to export a redacted troubleshooting bundle. |
| **Security** | The browsers signed in to Manage, each with a one-click **Sign out**. |
| **About** | App and device versions, hardware details, and open-source licences. |
The interface adapts cleanly to mobile browsers (folding navigation behind the `☰` menu) and automatically matches your browser's light or dark theme.

## Set up over the network

A new panel has no Home Assistant yet, so you finish setup from a phone or laptop on the same network:

1. **Open Manage.** With a network and no dashboard yet, the panel shows **Set up this panel** and the address to open, such as `http://192.168.1.50:8099`. Open it in a browser on another device. If the panel has no network, it says so and offers a button that opens Android's Wi-Fi settings.
2. **Sign in with the panel's code.** Click **Show a code on the panel** and type the 6-digit code that appears on the panel's screen. The code works once and expires after 5 minutes. Check **Remember this browser for 30 days** to stay signed in.
3. **Connect Home Assistant.** Open **Home Assistant & dashboard**. The panel looks for Home Assistant on its own and fills in the address (for example `http://homeassistant.local:8123`); correct it if needed. Then, in Home Assistant, open your profile, go to **Security**, create a **long-lived access token**, and paste it into **Home Assistant access token**.
4. **Pick a dashboard,** if your Home Assistant has custom dashboards.
5. **Add the panel in Home Assistant.** It appears under **Settings -> Devices & services** as a discovered ESPHome device; see [Getting started](getting-started.md#3-add-the-panel-in-home-assistant).

Manage runs over plain HTTP on your LAN, so set up on a network you trust (see [What plain HTTP on a LAN does not protect](#what-plain-http-on-a-lan-does-not-protect)).

## Changing settings

Every change you make on Manage validates and saves through the exact same checks as the panel's on-device menu: switches apply immediately, sliders apply on **Save**, and dialogs apply on confirmation. If a setting requires an app restart to take effect, the page tells you and offers **Restart now**. Sensitive actions—like turning the radio off—always ask for confirmation first.

Manage renders live values when each page loads rather than streaming updates over JavaScript, so refresh the page if you changed a setting simultaneously on the panel or in Home Assistant. *(The one exception is a docking tablet's Device page, which refreshes every 3 seconds while showing **Docked / Not docked**—with a **Pause** link whenever you want to freeze it—and never refreshes while a dialog is open.)* Every setting change is recorded in the **Log** with the administrator's name and the new value.

**Camera stream credentials:** Passwords for the ONVIF/RTSP stream are strictly write-only—once saved, neither the panel nor Manage will ever display the password again. Open the Sign-in dialog to update the username (leaving the password blank keeps the existing one), set a new password, or **Clear** both. Write the password down in your password manager when creating it so you can enter it into Home Assistant's ONVIF integration, Frigate, or UniFi Protect.

## Signing in

Manage offers two ways to authenticate:

1. **Continue with Home Assistant (recommended):** Redirects to your local Home Assistant login page so the panel never sees your password. Only **Home Assistant administrators** are granted access. Manage only talks to Home Assistant addresses on your local network (private IP or `.local` hostname)—never public or Nabu Casa URLs.
2. **Show a code on the panel:** Use this fallback if Home Assistant is offline. The panel displays a one-time 6-digit code for 5 minutes; enter it in your browser to sign in. *(If you sign in with a code before configuring a Home Assistant URL, that session resets once Home Assistant is configured.)*

Check **Remember this browser for 30 days** to stay signed in across browser restarts; otherwise your session ends when you close the browser (or after 12 hours). You can review and revoke active browser sessions anytime on the **Security** page. Changing the panel's Home Assistant address automatically signs out all active Manage sessions.

**Reboot safety:** Clicking **Reboot** always requires confirming a 6-digit code on the panel itself, since a reboot takes the panel offline for a while.

### Actions that need the panel's code

Just like **Reboot**, a few sensitive actions verify that someone is physically standing in front of the panel before running. When triggered from Manage, each one displays a one-time 6-digit code on the wall screen that you enter in your browser, so a stolen browser session cannot run them. On the panel itself under **Settings → Security**, those actions run directly without an extra code.

| Action | What it does |
|---|---|
| **Restart the app** | Restarts Glassworks without rebooting Android. |
| **Reboot** | Reboots the whole device, on a panel where Glassworks is allowed to (a device owner or a system app). |

**Fast multi-address fallback:** If your Home Assistant `.local` hostname resolves to both IPv6 and IPv4 addresses—for instance, when an mDNS reflector advertises an unreachable IPv6 address—Glassworks races connections across addresses like a modern browser so sign-in succeeds quickly without timing out.

## How it keeps you safe

Manage is built to stay safe on a home LAN with minimal attack surface:

- **Administrator-only verification:** Non-admin Home Assistant tokens are revoked immediately. An admin token is kept strictly in RAM for the duration of your browser session (so **All panels** does not prompt again), never written to disk, logs, or diagnostics, and revoked automatically in Home Assistant when you sign out, when the session expires, or when Manage stops. *(If the app crashes or restarts unexpectedly, you can revoke any leftover token under your Home Assistant profile → Security → Refresh tokens.)* The panel's own dashboard login token is completely separate and never exposed to Manage.
- **Hardened session cookies & CSRF protection:** Session cookies are `HttpOnly` and `SameSite=Strict`, and the panel stores only a hash of each cookie. Every form validates both `Origin` and a per-session CSRF token (the only cross-panel endpoint is `/manage/ha/token`, which verifies a Home Assistant admin token directly with Home Assistant).
- **Brute-force and spam limits:** Panel codes work once for a single browser and expire after 5 minutes. Five wrong guesses invalidate a code, 10 wrong guesses in 15 minutes pause code entry, and global rate limits cap new codes to 6 every 10 minutes (with a 30-second cooldown) so nobody can spam the wall screen.
- **Host header & timeout guards:** Requests must finish within 10 seconds and must target the panel's own IP address or local hostname, blocking DNS rebinding.
- **Zero third-party scripts & strict CSP:** Every page except **All panels** runs with zero JavaScript at all; **All panels** loads only a single local script served by the panel itself under a strict Content-Security-Policy.
- **Automatic log redaction:** Logs and diagnostic downloads automatically scrub tokens, API keys, passwords, query strings, Thread datasets, and MAC addresses. Still, always skim a diagnostics bundle before uploading it publicly in case a secret appears in an unusual format.

### What plain HTTP on a LAN does not protect

Like most local Home Assistant setups, Manage runs over `http://` because browsers do not trust self-signed certificates for private LAN IPs. Anyone able to sniff or intercept traffic on your local Wi-Fi network could potentially see:

- Your Manage session cookie (and, for sessions authenticated through Home Assistant, access tokens used by **All panels**) until you sign out
- Your Home Assistant login exchange or password if Home Assistant itself runs over `http://` (enabling HTTPS and multi-factor authentication on Home Assistant protects your account)
- A camera stream password typed on Manage (to keep it off the network completely, set it directly on the panel's screen instead)

Use Manage only on a trusted home network.

## For developers

The HTTP server lives in `dev.glassworks.manage.ManageServer`, backed by each frame's `ManageHost` implementation. See the [Pane API / Core README](../pane-api/src/main/java/dev/glassworks/README.md#the-manage-page) for integration details.

## Other panels, through Home Assistant

The **All panels** page (right below Overview in the sidebar) lets you monitor and configure every Glassworks panel in your home from a single screen—without any central server, shared keys, or extra Home Assistant integration.

1. **Single sign-in:** If you signed in to Manage using Home Assistant, **All panels** reuses that session automatically. If you signed in with a panel code (or after a panel restart), click **Continue with Home Assistant** once to sign in as an administrator. Opening another panel via **Manage** hands off a short-lived admin session so you do not have to log in again; clicking **Sign out** revokes the session cleanly.
2. **Live discovery:** The page queries Home Assistant for all ESPHome devices whose **Visit** link points to a Manage page on port `8099`, displaying each panel's area, IP address, version, and live status. Unreachable panels show as **Down** after 6 seconds, while panels that reject your credentials show **Refused**, **Busy**, or **No answer**. Any non-panel device or off-LAN address is ignored and never receives your token.
3. **One-click access:** Click **Manage** on any row to open that panel's own Manage page in a new tab, already signed in.
4. **Copy settings:** Pick a source panel and a destination panel to see a checklist of every setting that differs (*current value → new value*). Hardware-specific or unsupported options, credentials, and each panel's Home Assistant URL are automatically grayed out and never copied. Click **Copy** to apply only the checked changes (sensitive changes like radio roles confirm first).

### How cross-panel security works

No panel blindly trusts another panel. Instead, your browser sends your Home Assistant administrator token directly to each target panel over your LAN, and each target panel independently validates that token with its own Home Assistant instance (caching valid checks for 1 minute and rate-limiting requests). Before sending a token to any device, **All panels** confirms the device's address is on your local network and verifies its unauthenticated `/manage/api/hello` response matches the model Home Assistant expects.

Because `hello` only filters by model name and traffic runs over plain HTTP on your LAN, only adopt ESPHome devices you recognize and only use **All panels** on a trusted network. Sign out or close the tab when finished.

**Developer endpoints:** `GET`/`POST /manage/api/settings` (Bearer token, form-encoded `section`, `key`, `value`, and optional `answer=<id>` for confirmation prompts), `POST /manage/ha/token` (`token`, `next` for browser sign-in handoff), and `GET /manage/api/hello` (public model identification). All API endpoints allow CORS `*` and ignore cookies so cross-origin web pages cannot act on your Manage session.
