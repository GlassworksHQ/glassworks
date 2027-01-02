# The Manage page

Every Glassworks panel serves a built-in **Manage** web interface at `http://<panel-ip>:8099/` once set up. The easiest way to open it is clicking **Visit** on your panel's ESPHome device page in Home Assistant, or typing the panel's local IP address directly (for example, `http://192.0.2.40:8099/`).

Because Manage is part of Glassworks Core, every supported frame—from the Aqara S1 Plus to Android tablets and mirrors—has the exact same interface. You can check panel health, adjust every setting, review logs, download diagnostics, and even manage or copy settings across all the Glassworks panels in your house from a single browser tab.

> [!NOTE]
> Always open Manage using the panel's IP address (or Android hostname). Custom router DNS aliases like `panel.lan` or trailing dots are rejected to protect against DNS rebinding attacks.

## What's on it

| Page | What you can see and do |
|---|---|
| **Overview** | App version (plus a **Legacy** badge on Android 6–7 builds explaining engine limits), uptime, Home Assistant status, Wi-Fi status, web engine and memory usage, and every supported pane with its live state. Quick actions: **Reload dashboard**, **Restart app**, **Reboot** (when device owner), and **Check for updates**. |
| **All panels** | Look after every Glassworks panel from one page: how each one is doing, what's on its screen, which one it is on the wall, updates and restarts, one setting on many panels, and a backup of them all ([details below](#other-panels-through-home-assistant)). |
| **Remote** | See this panel's screen, and use it from your browser once someone at the panel has allowed it ([details below](#remote-control)). |
| **Home Assistant & dashboard, Screen, Sound, Appearance, and each pane** | Every setting from the panel's on-device settings menu, laid out in the same order with live editing. **Sound** sets the master volume for everything the panel plays. The volume and, while it isn't set by the room, the screen's brightness stand over a lamp as high as they are: use **−** and **+**, or on a computer click a height on the light. Under **Appearance**, pick the color theme for Glassworks overlays, a lamp each in its own colors: **Home Assistant** (used by default for overlays over a dashboard, following your dashboard's own colors—keeping any accent color you picked in Home Assistant, or pairing your primary color with a nearby shade when Home Assistant's accent is still untouched), five built-in themes, and a custom theme you can dial in with your browser's color picker. Home Assistant's own colors bring their light and dark with them. For any other theme, choose light or dark below the lamps, or let it follow Home Assistant's dark mode; every built-in and custom theme keeps both of its colors as picked. The voice overlay and the timers both use the theme. The Screen page also says why the screen last came on, dimmed, or went off ([screen history](#screen-history)). Screen and supported panes also include one-click [Home Assistant blueprints](blueprints.md#adding-one-from-the-manage-page). Each pane page has an on/off toggle beside its name, live status details, and a lamp: high while the pane runs, low when something is wrong or keeps it from running for now, and out while it's off or this panel can't run it. |
| **Device page** *(e.g. S1 Plus or Pixel Tablet)* | Hardware-specific details that do not belong to a single pane: on the S1 Plus, **Block Aqara cloud**, disabled Aqara apps, radio mode shortcut, and **Silent updates**; on Android tablets, **Silent updates**, device owner status, dock status, model, and Android version ([Silent updates](esphome.md#silent-updates)). |
| **Network** | The Wi-Fi network the panel is on, with **Change** to move it to another one. Verified against Home Assistant for admin sessions (or with a panel code when signed in offline), and the panel goes back to its old network on its own if the new one doesn't work ([details below](#changing-the-panels-wi-fi)). |
| **Log** | Rolling 7-day log persisted across reboots. Filter by warnings or errors, search by keyword, or click **Download diagnostics** to export a redacted troubleshooting bundle. |
| **Backup** | Download this panel's settings as a file, or restore one after reviewing every change ([details below](#back-up-and-restore-settings)). |
| **Security** | Lists every browser currently signed in to Manage, with one-click **Sign out**. Below it are the [settings PIN](#settings-pin) and sensitive actions: **Allow setup over the network**, **Close setup over the network**, **Remote control**, and **Reset the panel** ([details below](#sensitive-actions-and-panel-codes)). On devices where Glassworks manages USB debugging authorization (the lululemon Mirror and the Aqara S1 Plus), a Home Assistant administrator can also allow a new computer and remove allowed ones here. |
| **Shards** *(non-Play builds)* | Install, update, and remove official shards and browse community shards from `glassworks.dev` or administrator-added HTTPS shard catalogs. Glassworks doesn’t review third-party code. A Home Assistant administrator confirms installs in Manage without a code from the panel. Only install shards from publishers you trust. The panel also contacts package hosts and rechecks saved links for updates. |
| **About** | App and frame versions, hardware frame ID, and open-source licenses. |

The interface adapts cleanly to mobile browsers (folding navigation behind the `☰` menu) and automatically matches your browser's light or dark theme.

A few actions intentionally stay on the physical panel because they require being in front of the device or handling sensitive keys: initial Wi-Fi Bluetooth approval, opening Aqara's stock Android settings, QR codes, and pasting a raw Thread dataset (which carries your Thread network key and should not travel over plain HTTP). All other pane controls—including radio roles, Zigbee stack selection, Thread join/leave, wall base switches, Bluetooth proxy mode, camera privacy and ONVIF credentials, and time zone selection—work right from Manage.

## Set up over the network

If a panel is already on Wi-Fi (or broadcasting its temporary setup Wi-Fi), you can finish setting it up from a laptop or phone at `http://<panel-ip>:8099/setup` with no USB cable and no typing on the wall screen. Kiln links directly here on its Done screen, and touchless devices like the lululemon Mirror show the address and QR code right on their setup screen.

1. **Pair:** Click **Show the code on the panel**. A 6-digit code appears on the panel's screen; type it into your browser and click **Pair** to prove you are physically near the panel.
2. **Wi-Fi** *(shown only when the panel is not yet connected to a network)*: Choose your Wi-Fi network and enter the password. The panel closes its temporary setup Wi-Fi and joins your home network, showing its progress and new home-network address on its screen. *(If your browser can still reach the setup hotspot 45 seconds later, joining did not start and the page offers **Try again**.)* Once your phone or laptop is back on your home Wi-Fi, open `http://<panel-ip>:8099/setup` at the panel's new IP address and pair again with a fresh 6-digit code—pairing sessions are bound to the client IP, so switching networks starts a new session.
3. **Home Assistant:** Confirm the discovered Home Assistant address (or enter it manually), sign in, and pick a dashboard if your Home Assistant has custom dashboards.
4. **Radio:** On frames with a radio, choose your radio role and view the Home Assistant next steps.
5. **Done:** Finishes setup and closes the pairing session.

| Pairing behavior | Details |
|---|---|
| Rate limits | 5 attempts per code; 10 wrong attempts in 15 minutes temporarily lock entry; at most 6 new codes per 10 minutes. |
| Session duration | Ends on **Done**, after 30 minutes of inactivity, or after 2 hours total. |
| Browser binding | Locked to the specific browser and client IP that paired. |
| Unpaired access | Shows read-only setup status and rejects all changes. |

**Re-enabling network setup after Home Assistant adoption:** Once Home Assistant adopts the panel, network setup pairing closes automatically so nobody else on your LAN can reconfigure it. To reopen pairing for 30 minutes later:

- Press **Allow setup over the network** on the panel's ESPHome device page in Home Assistant (under Configuration), or
- Open **Settings → Security → Allow setup over the network** on the panel, or on the Manage page (or via the Manage API), or
- Reconnect with Kiln over USB (Kiln enables it automatically on the Done screen).

To close it again before the 30 minutes end, use **Settings → Security → Close setup over the network** on the panel, or on the Manage page (or via the Manage API). Closing also ends setup on any computer that paired and closes the panel's setup Wi-Fi.

**Touchless panels:** On devices without a touchscreen (such as the lululemon Studio Mirror), the panel displays its setup QR code and URL automatically, keeps the screen awake until Home Assistant adopts it, and dismisses the pairing code as soon as it is used or expires.

> [!NOTE]
> Because browsers do not trust HTTPS certificates for arbitrary local IP addresses, `/setup` runs over plain HTTP/WebSocket on your LAN. When configuring Wi-Fi over the panel's own setup hotspot, traffic is encrypted over the air with WPA2 using the password displayed on the panel's screen.

### The panel's own Wi-Fi

If a panel cannot reach Wi-Fi during setup, it can broadcast its own temporary hotspot so you can configure it from any phone (including iPhone) with no USB cable and no Bluetooth:

1. **When it starts:** Opens automatically if the panel has had no network connection for 3 minutes after startup (unless a [settings PIN](#settings-pin) is set on a touch panel), or immediately when you tap **Use your phone instead** on the Wi-Fi setup screen. It never activates while the panel is already connected to a network.
2. **Join the hotspot:** Scan the QR code on the panel with your phone's camera (or enter the displayed network name and password manually). On the Aqara S1 Plus, iOS and Android 11+ open the setup page automatically like a captive portal; on other devices, open `http://<address>:8099/setup` in your browser and pair with the 6-digit code.
3. **Send your home Wi-Fi:** Pick your home network from the scan list (or type a hidden SSID under **Other…**) and enter its password. The panel shuts down its hotspot, connects to your home network, and shows connection status along with its new home-network IP address on its screen (you can also find the IP in your router's DHCP list or in Home Assistant once discovered). Reconnect your phone to your normal Wi-Fi, open `http://<panel-ip>:8099/setup` at that new IP, and pair again with a fresh 6-digit code to continue setting up Home Assistant and the radio.
4. **When it closes:** Stops automatically as soon as Wi-Fi is submitted, after 15 minutes (or Android's shorter idle timeout when nobody joins), or when you tap **Close setup Wi-Fi**. If connecting to your home Wi-Fi fails, the panel retries for 3 minutes before reopening its setup hotspot (unless you explicitly tapped **Close setup Wi-Fi**, or a [settings PIN](#settings-pin) is set on a touch panel: then open it again from Settings).

**Platform details:** On Android 8+, Glassworks uses Android's local-only 2.4 GHz hotspot (`Glassworks_…` on the S1 Plus with the updated radio bundle, `AndroidShare_…` on most other devices). Android 13+ requests the *Nearby devices* permission, while Android 8–12 require Location enabled. Android 6–7 opens a `Glassworks-…` hotspot and restores previous hotspot settings when finished. If Wi-Fi is switched off completely on Android 10+, the setup screen offers a **Turn on Wi-Fi** shortcut first.

## Changing settings

Every change you make on Manage validates and saves through the exact same checks as the panel's on-device menu: switches apply immediately, sliders apply on **Save**, and dialogs apply on confirmation. If a setting requires an app restart to take effect, the page tells you and offers **Restart now**. Sensitive actions—like turning the radio off—always ask for confirmation first.

Manage renders live values when each page loads rather than streaming updates over JavaScript, so refresh the page if you changed a setting simultaneously on the panel or in Home Assistant. *(The one exception is a docking tablet's Device page, which refreshes every 3 seconds while showing **Docked / Not docked**—with a **Pause** link whenever you want to freeze it—and never refreshes while a dialog is open.)* Every setting change is recorded in the **Log** with the administrator's name. For a pick from a list on a panel's own page, the Log also says what was picked.

**Camera stream credentials:** Passwords for the ONVIF/RTSP stream are strictly write-only—once saved, neither the panel nor Manage will ever display the password again. Open the Sign-in dialog to update the username (leaving the password blank keeps the existing one), set a new password, or **Clear** both. Write the password down in your password manager when creating it so you can enter it into Home Assistant's ONVIF integration, Frigate, or UniFi Protect.

### Screen history

Wondering why the screen came on at 3 am? Below its settings, the **Screen** page lists the latest 10 times the screen came on, dimmed, or went off, newest first, each with its reason: "On, because someone was near" or "Off, nobody around for 2 minutes". Lines in grey didn't change the screen. They say what kept it on after it would have turned off or dimmed ("Stayed on, because a notification was showing"), or what didn't wake it ("Someone was near, but that doesn't wake this screen").

The list names only the kind of reason, never a notification, an entity, or a shard. It's kept in memory, so it starts over whenever Glassworks restarts. The panel can't tell its power button from Android itself, so those share one reason: "by the power button or Android".

### Changing the panel's Wi-Fi

You can move a panel that is already set up to another Wi-Fi network from **Settings → Network** on the panel, or from the **Network** page on Manage. Pick a network from the list of networks nearby (or type a hidden network's name), enter its password, and select **Join**. For a network the panel already knows, leave the password empty to use the saved one. If you type one, it replaces the saved one even if it's wrong, because Android can't give the old one back. The exception is a network saved outside Glassworks, such as during Aqara's own setup: Android keeps that password, and the panel joins with it. On Manage, Home Assistant administrators can submit it directly (after a live admin check), while offline panel-code sessions also enter a 6-digit code shown on the panel ([details below](#sensitive-actions-and-panel-codes)).

> [!NOTE]
> Manage runs over plain HTTP, so someone on your network could read the Wi-Fi password as your browser sends it. To keep it off the network, change Wi-Fi on the panel's screen instead ([what plain HTTP doesn't protect](#what-plain-http-on-a-lan-does-not-protect)).

> [!WARNING]
> **On the Aqara S1 Plus, don't open the WLAN page in Aqara's own settings app.** As soon as it opens, the panel forgets every saved Wi-Fi network except the one it's on, and selecting **Connect** there drops that one too, before the new network is up. With a mistyped password, the panel can be left with no network at all. Change Wi-Fi on the **Network** page instead.

The panel keeps its current network saved the whole time, so a mistake can't strand it:

1. **The change starts:** The panel leaves its network a couple of seconds after you select **Join**. The Wi-Fi row says where it's going and that it comes back within 2 minutes if the new network doesn't work.
2. **It stays if it works:** The change counts once the panel is on the new network and can reach Home Assistant over it. It has about a minute and a half for that. If the panel doesn't have a Home Assistant address yet, being on the network is enough.
3. **It goes back on its own if not:** With a wrong password, a network it can't connect to, or a network where Home Assistant doesn't answer, the panel is on its old network again within 2 minutes of selecting **Join**. The Wi-Fi row then says what happened, in amber. Android doesn't always tell the panel that a password was wrong, so the row may only say that it could be.
4. **A restart doesn't lose the way back:** If the app or the panel restarts in the middle of a change, it finishes the change when it starts again. Once Wi-Fi is on, it keeps the new network only if Home Assistant answers there within a minute, and goes back otherwise.
5. **If even the old network is gone:** In the rare case the old network doesn't come back either, the row says so, and the panel opens its [setup Wi-Fi](#the-panels-own-wi-fi) once it has been offline for a few minutes, as it does after any new Wi-Fi details. With a [settings PIN](#settings-pin) on a touch panel it doesn't open by itself: open Settings on the panel, enter the PIN, and choose **Network → Set up Wi-Fi**. It keeps checking every minute, and settles as soon as the old network is back or Home Assistant answers on whatever network the panel is on. Every few minutes it also tries the new network again if Android still has it saved and its password wasn't wrong, so if the old one is gone for good, the panel can end up on the new one once Home Assistant answers there. Android may forget a new network the panel never got onto; then connect it again through the setup Wi-Fi. While the setup Wi-Fi is open, most panels can't try, so this can take 15 to 20 minutes.

If someone sends the panel Wi-Fi details over Bluetooth, from Kiln, or from the setup page while a change is under way, that newer network wins: the change stops, and nothing takes the panel off it, even if the panel restarts. The network the change was trying is forgotten, unless it was saved before. If the newer network doesn't work, the panel goes back to the one it started from.

**After a restart:** Both networks stay saved, and when one router has both (a main and an IoT network, for example), Android may come up on the old one. If the panel sees the network you chose within 15 minutes of starting, it moves there once after each restart, as a normal change with the same check and the same way back. If Home Assistant doesn't answer on the old network, the panel first gives it 45 seconds there, because after a power cut Home Assistant can take longer to start than the panel. If it doesn't answer on the chosen network either, the panel goes back and tries again as soon as Home Assistant answers, or after 5 minutes, then 10, 20, 40 and 60. If Home Assistant answers on the old network but not on the chosen one, the panel stays on the old one from then on. To go back to the old network for good, change it on the **Network** page rather than in the device's own settings, or the panel moves again at its next restart. A hidden network isn't picked again this way, because the panel can't see it.

Android may also move between two saved networks by itself while the panel runs, often to the one with the stronger or faster signal, even hours after a change that worked. The panel doesn't move back until its next restart. If it matters which one it uses, [forget the other network](#forget-a-saved-network).

### Forget a saved network

The **Network** page lists the panel's other saved networks under the Wi-Fi row, on the panel and on Manage. Select **Forget** next to one so the panel stops using it. It asks for confirmation first (and offline panel-code sessions also enter a 6-digit code shown on the panel). The panel stays on its current network, which isn't in the list: to forget that one, change to another first. To use a forgotten network again, you'll need its password. If it's the only other one saved, the question says so: without it, the panel has no network to go back to if the current one stops working.

Android lets an app forget only the networks it saved itself, unless the app manages the whole device. So the panel can't forget a network saved outside Glassworks, such as during Aqara's own setup on an S1 Plus, and says so when you try. On a device with Android's own Wi-Fi settings, forget it there. The list is empty while the panel isn't on Wi-Fi or is still changing networks, and it's left out where Glassworks can't change Wi-Fi.

**Finding the panel afterward:** The Manage page you sent the change from loses the panel while it switches, and the new network can give the panel another address. Open it again with **Visit** on its device page in Home Assistant, which follows the panel to its new address. If the new network doesn't work, the panel comes back to the old one, usually at the same address.

The password goes to Android's Wi-Fi settings and nowhere else: neither surface shows it again, and it never appears in the Log or the diagnostics. Network names stay out of both too. **Copy settings** and the settings API that All panels uses never read or change Wi-Fi.

If the row says Android couldn't save the new network (Android 6 and 7 only), restart the panel and change Wi-Fi again if it isn't on the new network.

**Where it's available:** Changing Wi-Fi needs Android to let Glassworks add and select networks itself, and to tell it which network it is on, so it knows the way back. That's the case on Android 6–9 devices, on Android 10 (the Aqara S1 Plus) when Glassworks may draw over other apps, and on any device where Glassworks is the [device owner](../frames/generic-android/README.md#device-owner), as long as the app has location access. Elsewhere Android only lets apps *suggest* a network, and a suggestion never moves a device off a network that works, so the Network page shows the current connection and says to change Wi-Fi in Android's settings instead.

**If the Network page says Glassworks has to be allowed to draw over other apps, or needs location access:** Kiln and the install script allow both, but a panel set up by hand can miss them. The S1 Plus has no Android settings to allow them in, so do one of these:

- Connect the panel to a computer and run Kiln's [Finish setting up](https://kiln.glassworks.dev/aqara-s1-plus/set-up). It keeps your settings.
- Or use adb. For drawing over other apps: `adb shell appops set sh.edm.s1kiosk SYSTEM_ALERT_WINDOW allow`. For location access: `adb shell pm grant sh.edm.s1kiosk android.permission.ACCESS_FINE_LOCATION`.

Then open the Network page again. If it still asks for location access, location itself is switched off in Android. On the S1 Plus it is normally on. The panel also needs to draw over other apps to show the code Manage asks for.

## Back up and restore settings

**Backup**, under System, saves the panel's settings to a `.json` file on your computer. Use it before a reset, or to set up another panel the same way.

**To restore**, choose the file and click **Review changes**. Nothing changes yet: the page lists every setting that differs (*current value → value in the file*), and only the ones you leave checked are restored.

- **Changes that ask first**, such as the radio's role, show their question and start unchecked.
- **One panel's own settings** (its dashboard, screen rotation and relay names) also start unchecked. Check them only if the file came from this panel.
- **A setting that only shows with another one**, such as a pane's settings while the pane is off, says so and comes back in the same step. If it turns out to belong to one panel, asks first, or isn't what the list said, the page offers it again and leaves it to you.
- **Settings this panel doesn't have**, or values it can't take, are listed and left alone.

**Restore** brings back everything you left checked and nothing else. If the panel refuses a change or something didn't come back, the page says so.

The file stays in the panel's memory until you click **Done** or **Cancel**, for up to 30 minutes, and it's gone if the app restarts.

**What isn't in the file:** the [settings PIN](#settings-pin), passwords and other sign-ins, the panel's Home Assistant address and sign-in, Wi-Fi, the radio's Zigbee or Thread network, whether a relay is on, installed shards, and lists inside a shard's settings. A pane that was off when you saved has only its on/off in the file. The file does hold web addresses you typed in, such as a custom sound's, unless they have a `?`, `#` or `@` in them: those can carry a token, so the page asks you to type them again. Look through the file before you share it.

## Remote control

**Remote** shows this panel's screen in your browser. Seeing it takes a Home Assistant administrator, as it does from [All panels](#other-panels-through-home-assistant), and the panel checks that with Home Assistant again every few minutes. If Home Assistant stops answering, whoever is in control can go on for up to 15 minutes after its last answer. If it's been more than 12 hours since you signed in with Home Assistant, or the app has restarted since, the page starts with **Continue with Home Assistant** and comes back to itself. Touching it also has to be allowed once:

- On the panel: **Settings → Security → Remote control → Allow**.
- From Manage: the same row on the **Security** page (as a Home Assistant administrator).

It's off until then, and stays on until someone turns it off in the same place.

Then click **Take control** on the Remote page. The picture stays dim until a live one arrives, and again if they stop coming. Touches only go out while it's live, and one that reaches the panel too late isn't made. If the connection is too slow to touch the screen, the page says so. Click to tap, hold to hold, and drag or scroll to swipe. **Back**, **Dashboard** and **Wake the screen** do what they say.

**On the Overview** you see a drawing of the panel. With the same yes at the panel, **Show it live** puts its real screen there, only to look at, for up to two minutes at a time. It also stops when you switch to another tab or leave the page, when someone presses **Stop** at the panel, and when someone takes control on the Remote page. While the panel's screen is dark, or shows its settings, a QR code or an entity's details, the drawing stays. The panel says *"Alex is watching this panel"* the whole time. Watching neither wakes its screen nor keeps it on, and the pictures aren't kept anywhere.

**The panel always says so.** *"Alex is controlling this panel"* stays at the top of its screen the whole time, with a **Stop** button on panels with touch. A panel that can't show that can't be controlled.

**It ends by itself** 20 seconds after your browser goes away, after 10 minutes without a touch, when you sign out, and when Security turns it off. One browser controls a panel at a time, and anyone touching the panel itself goes first.

**What it can't reach:** the panel's settings menu, its setup, its QR codes and other Android apps. Change settings on the panel's other Manage pages instead. Lists and dialogs that some cards open in a window of their own aren't in the picture either: **Back** closes one. Everything else you see works as if you stood there, including locks and buttons on your dashboard, so allow it only if you're fine with every Home Assistant administrator having that.

## Signing in

Manage offers two ways to authenticate:

1. **Continue with Home Assistant (recommended):** Redirects to your local Home Assistant login page so the panel never sees your password. Only **Home Assistant administrators** are granted access. Manage only talks to Home Assistant addresses on your local network (private IP or `.local` hostname)—never public or Nabu Casa URLs.
2. **Show a code on the panel:** Use this fallback if Home Assistant is offline. If the panel can't reach Home Assistant when you click **Continue**, the page says so and offers this instead of sending you to a page that won't load. The panel displays a one-time 6-digit code for 5 minutes; enter it in your browser to sign in. *(If you sign in with a code before configuring a Home Assistant URL, that session resets once Home Assistant is configured.)* If the panel has a [settings PIN](#settings-pin), the page asks for it next.

Check **Remember this browser for 30 days** to stay signed in across browser restarts; otherwise your session ends when you close the browser (or after 12 hours). You can review and revoke active browser sessions anytime on the **Security** page. Changing the panel's Home Assistant address automatically signs out all active Manage sessions.

**Staying signed in to Manage isn't the same as staying signed in to Home Assistant.** The panel keeps your Home Assistant sign-in for 12 hours at most, and only in memory. After that, or after the app restarts, you're still signed in to Manage, and ordinary settings work as before. The next thing that needs an administrator asks you to **Continue with Home Assistant**, which means signing in there again.

**Reboot safety:** Clicking **Reboot** asks for confirmation in your browser when signed in as a Home Assistant administrator (re-checking your admin status with Home Assistant), or requires a 6-digit code on the panel when signed in offline with the panel's code, since rebooting briefly pauses any Zigbee/Thread radio network hosted on the panel.

### Sensitive actions and panel codes

When you are signed in to Manage with **Home Assistant**, Glassworks re-checks with Home Assistant that your session still belongs to an administrator (cached for 5 minutes) and shows a confirmation dialog where appropriate—without making you walk to the panel for a 6-digit code. A remembered browser stays confirmed for the rest of those 5 minutes when the app restarts, so you can install several shards in a row. Creating a token and approving an app always ask Home Assistant right then. When the panel no longer has your sign-in, Manage offers **Continue with Home Assistant** and brings you back to the same page, with what you had typed in the form. Passwords, codes and files are never kept, and neither is a link with a `?`, `#` or `@` in it. Nothing is sent or run until you click again. If Home Assistant says you're no longer an administrator, that browser is signed out of Manage.

When you are signed in offline with the **panel's code** (instead of Home Assistant), these actions still display a one-time 6-digit code on the wall screen before running, and administrator-only actions (Remote control, shards, and ADB controls) stay unavailable. On the panel itself under **Settings → Security**, those actions run directly without an extra code. [Changing the panel's Wi-Fi](#changing-the-panels-wi-fi) or [forgetting a saved network](#forget-a-saved-network) from the **Network** page follow the same rule.

| Action | What it does |
|---|---|
| **Remote control** | Lets Home Assistant administrators use the panel's screen from the [Remote](#remote-control) page. Turning it off again needs no extra check. |
| **Allow setup over the network** | Reopens `/setup` network pairing for 30 minutes ([Set up over the network](#set-up-over-the-network)). |
| **Close setup over the network** | Shown while pairing is open. Closes network pairing right away, disconnects any paired setup browser, and shuts down the panel's setup Wi-Fi. |
| **Reset the panel** | Resets the Glassworks app to factory defaults (without wiping Android). Shows a clear summary of what gets cleared and what stays before running. |

**Before you reset:** save a [backup](#back-up-and-restore-settings) if you want your settings back afterward. The backup doesn’t include installed shards.

**What a reset clears:** Glassworks resets app and pane preferences, clears setup answers and the dashboard sign-in, signs browsers out of Manage, and revokes API clients. It removes installed shards and custom catalogs. On Google Play builds it turns off built-in shards and clears their data. The app restarts in setup. Glassworks also asks Home Assistant to revoke the dashboard's refresh token (if Home Assistant is offline or moved, Glassworks clears its local copy anyway and logs a note so you can revoke the old token under your Home Assistant profile → **Security → Refresh tokens**).

**What a reset keeps:** Android's Wi-Fi connection, the installed Glassworks app, the rolling Log, your Sendspin player identity and pairings, your radio configuration (keeping any active Zigbee or Thread network running—turn the radio off on its own page if you want to stop it), and your panel's device entry and ESPHome encryption key in Home Assistant. To remove the panel from Home Assistant as well, delete it from Home Assistant's ESPHome integration.

**Fast multi-address fallback:** If your Home Assistant `.local` hostname resolves to both IPv6 and IPv4 addresses—for instance, when an mDNS reflector advertises an unreachable IPv6 address—Glassworks races connections across addresses like a modern browser so sign-in succeeds quickly without timing out.

## Settings PIN

A PIN is optional and off by default. Set one if children, guests or tenants can reach the panel and you'd like its settings to stay as they are. It's 4 to 8 digits, under **Settings → Security → Settings PIN** on the panel, or on Manage's **Security** page.

**What it does**

- **On the panel**, the settings menu asks for the PIN on a keypad every time it opens, however you open it: the corner taps, the notification, or an intent. Closing the menu locks it again. So does the screen going off. A menu left alone closes after 5 minutes, and the keypad after 30 seconds.
- **When the panel is offline**, it stays on the dashboard (or a neutral connecting screen if it started offline) instead of opening the Wi-Fi setup screen, the setup Wi-Fi hotspot, or Bluetooth setup by themselves, and goes back to the dashboard as soon as its network returns. To recover Wi-Fi without a network, open Settings with the corner taps, enter the PIN, and choose **Network → Set up Wi-Fi**. On a panel that shows its relays while offline, those stay in reach the whole time. The screen stays on while the setup Wi-Fi is open, so you can finish on your phone. Closing Wi-Fi setup, turning the screen off, the network coming back, or 5 minutes without a touch once the setup Wi-Fi or Bluetooth setup has ended locks it again, and stops any setup Wi-Fi or Bluetooth setup it opened.
- **On Manage**, signing in with the code the panel shows asks for the PIN too. Otherwise anyone at the panel could ask for a code from their phone and skip the keypad.
- **The dashboard is never locked.** The PIN is about managing the panel, not using it.
- **On a panel without touch**, such as the lululemon Mirror, there's no menu or keypad to lock, so the PIN only covers signing in to Manage with the code, and offline Wi-Fi recovery stays automatic.

**If you forget it,** sign in to Manage with Home Assistant as an administrator. That sign-in never asks for the PIN, and it can change the PIN or turn it off without the current one. That's also why a panel needs a Home Assistant on your local network before it takes a PIN, and why its address has to stay on your network while there is one. A browser signed in with the panel's code has to give the current PIN first. On the panel, being in the menu is enough. A [reset](#sensitive-actions-and-panel-codes) clears the PIN.

**It counts for one Home Assistant.** The PIN remembers the address it was set with. If that address changes any other way than in the panel's settings or on Manage, for example because Home Assistant got a new one from your router, its administrators can't sign in to Manage until the old address is back, or someone who knows the PIN sets it again. For the same reason, while a PIN is set, the panel takes a new address only if it's on your network and Home Assistant answers there. Otherwise, anyone who could point the panel at a Home Assistant of their own could turn the PIN off. Giving Home Assistant a fixed address in your router avoids this. Its `homeassistant.local` name doesn't on Android 11 and older, the S1 Plus included, where the panel uses the address behind the name.

**Wrong tries are limited.** After five in a row, the next try waits 30 seconds, then 1 minute, 5 minutes and 15 minutes. The panel and Manage share one count, and restarting the app or the panel, or changing its clock, doesn't shorten the wait. The right PIN clears it.

**Browsers that are already signed in:** setting or changing the PIN signs out every browser that signed in with the panel's code, except the one you did it from. Browsers signed in with Home Assistant stay signed in.

**What it doesn't do:** it keeps people from changing the panel's settings. It doesn't stop someone with adb access or the hardware in their hands. It also doesn't cover:

- **Other setup steps**, such as signing in again if Home Assistant moved or signed the panel out (and Wi-Fi setup on a panel without touch, where there's no keypad). While a setup Wi-Fi hotspot is on after you opened Wi-Fi setup, the setup page takes the panel's code alone, but it can only change the Wi-Fi.
- **Setup over the network while someone allowed it** ([Set up over the network](#set-up-over-the-network)). With a PIN set, it stays closed until you allow it, even if Home Assistant hasn't added the panel yet. Allowed in the panel's settings, on Manage, or via the Manage API's `open-setup` action (which verifies a Home Assistant administrator against the trusted Home Assistant), the setup page can change everything for those 30 minutes. Allowed with the button in Home Assistant, it can't change anything while a PIN is set.
- **A network someone else runs.** Whoever moves the panel to their own Wi-Fi, with a server there that pretends to be your Home Assistant at the same address, can get past the PIN. An `https://` address with a real certificate prevents that.

The panel stores only a salted, slow hash of the PIN. The PIN is never in the Log, diagnostics, a backup, Copy settings or the settings API. The Log does say when it was set, changed or turned off, and by whom.

## How it keeps you safe

Manage is built to stay safe on a home LAN with minimal attack surface:

- **Administrator-only verification:** Non-admin Home Assistant tokens are revoked immediately. An admin's sign-in is kept in RAM only, for 12 hours at most (so **All panels** does not prompt again), and never written to disk, logs or diagnostics. The panel revokes it in Home Assistant when the 12 hours are up, when you sign out, when your session expires, and before it restarts the app. *(If the app is updated or stops unexpectedly, Home Assistant doesn't answer, or the browser with **All panels** open disappears without closing the page just before a restart, it can stay listed under your Home Assistant profile → Security → Refresh tokens. The panel no longer has it then. You can delete it there, and Home Assistant drops it after 90 days without use. The same can happen to a sign-in finished in the last second before a restart, and to a token from **All panels** that Home Assistant refused.)* For a remembered browser, the panel also writes down when Home Assistant last confirmed you, never with what. 1.3.0-beta.2 saved a remembered browser's sign-in encrypted on the panel. That copy is deleted the next time the browser opens Manage, or when its session expires. The panel's own dashboard login token is completely separate and never exposed to Manage.
- **Hardened session cookies & CSRF protection:** Session cookies are `HttpOnly` and `SameSite=Strict`, and the panel stores only a hash of each cookie. Every form validates both `Origin` and a per-session CSRF token (the only endpoints other panels' pages can use are `/manage/ha/token` and `/manage/api/`, which take a Home Assistant administrator's token instead of the cookie and check it directly with Home Assistant).
- **Brute-force and spam limits:** Panel codes work once for a single browser and expire after 5 minutes. Five wrong guesses invalidate a code, 10 wrong guesses in 15 minutes pause code entry, and global rate limits cap new codes to 6 every 10 minutes (with a 30-second cooldown) so nobody can spam the wall screen.
- **Host header & timeout guards:** Requests must finish within 10 seconds and must target the panel's own IP address or local hostname, blocking DNS rebinding.
- **Zero third-party scripts & strict CSP:** Manage's pages work without JavaScript. The exceptions are **All panels** and **Remote**, and **Security** on panels that manage USB debugging: their scripts come from the panel itself, under a strict Content-Security-Policy.
- **Automatic log redaction:** Logs and diagnostic downloads automatically scrub tokens, API keys, passwords, query strings, Thread datasets, and MAC addresses. Still, always skim a diagnostics bundle before uploading it publicly in case a secret appears in an unusual format.

### What plain HTTP on a LAN does not protect

Like most local Home Assistant setups, Manage runs over `http://` because browsers do not trust self-signed certificates for private LAN IPs. Anyone able to sniff or intercept traffic on your local Wi-Fi network could potentially see:

- Your Manage session cookie, which works until you sign out or the session expires. For up to 12 hours after you sign in with Home Assistant, it can also get access tokens as **All panels** does
- Your Home Assistant login exchange or password if Home Assistant itself runs over `http://` (enabling HTTPS and multi-factor authentication on Home Assistant protects your account)
- A camera stream password typed on Manage (to keep it off the network completely, set it directly on the panel's screen instead)
- A Wi-Fi password typed on Manage to [change the panel's Wi-Fi](#changing-the-panels-wi-fi) (to keep it off the network completely, change Wi-Fi on the panel's screen instead)

Use Manage only on a trusted home network.

## For developers

The HTTP server lives in `dev.glassworks.manage.ManageServer`, backed by each frame's `ManageHost` implementation. See the [Pane API / Core README](../pane-api/src/main/java/dev/glassworks/README.md#the-manage-page) for integration details.

## Other panels, through Home Assistant

The **All panels** page (right below Overview in the sidebar) lets you look after every Glassworks panel in your home from a single screen—without any central server, shared keys, or extra Home Assistant integration.

1. **Single sign-in:** If you signed in to Manage using Home Assistant, **All panels** reuses that session automatically. If you signed in with a panel code, or more than 12 hours ago, or the app restarted, click **Continue with Home Assistant** once to sign in as an administrator. An install or restart you start from this page, on the panel it's served from too, finishes without signing in again. Opening another panel via **Manage** hands off a short-lived admin session so you do not have to log in again; clicking **Sign out** revokes the session cleanly.
2. **Live discovery:** The page asks Home Assistant for every ESPHome device whose **Visit** link points to a Manage page on port `8099`. Unreachable panels show as **Down** after 6 seconds, while panels that reject your credentials show **Refused**, **Busy**, or **No answer**. Any non-panel device or off-LAN address is ignored and never receives your token.
3. **How each panel is doing:** The headline says whether they're all fine. Your panels stand over one lamp, each in its own shape, and one that needs you goes dark. Below, each has its area, model, version and uptime, the ones that need you first, with what's wrong: a lost connection, a pane with a problem, or a panel that can't be reached. The page checks again every minute while you look at it.
4. **One-click access:** Click **Manage** on any panel to open its own Manage page in a new tab, already signed in.

### What you can do from there

Each panel has these on its own row, most of them under **···**. The buttons below the rows do them for every panel you leave checked.

| Action | What it does |
|---|---|
| **See the screen** | Shows what's on the panel's screen now. It takes the place of the drawing over the lamp. Click it to see it large and take a new one. A dark screen isn't woken. Where the panel can still draw its dashboard, you see what it shows once it wakes; otherwise it says there's nothing to show until someone wakes it. |
| **Show which one** | Wakes the panel and puts its name across its screen for 12 seconds, so you can tell which one on the wall it is. A tap closes it, and a screen that was turned off goes dark again. |
| **Reload dashboard**, **Restart app**, **Reboot panel**, **Check for updates** | The same as on the panel's own Overview. Restarting or rebooting takes a second click. |
| **Install update**, **Install frame update** | Shows when the panel has found an app or frame update it can install itself. On a tablet where Android asks before each app install, someone still has to tap it on the panel. |
| **Back up** | Saves the panel's settings as a file its [Backup](#back-up-and-restore-settings) page can restore. For several panels, you get one `.zip` with a file for each. |

**Open its screen**, under **···**, goes to that panel's [Remote](#remote-control) page. Destructive or credential-bearing actions—factory reset, third-party shard uploads, Network ADB, and Wi-Fi credentials—stay on each panel's own Manage page and off the fleet API.

**The Settings tab** has your panels' settings as each panel's own page shows them. At the top, *Applying settings to* says which panels they're for: all of them, until you pick others. A panel that can't be reached keeps its settings. If you pick panels one by one, a panel that comes back later isn't added to them.

- **A change saves at once** on every panel you picked, and the row says where it's saved and where it isn't. **Undo** gives each panel back the value it had, until someone changes it again. For a custom color, which also picks the Custom theme, it brings back the theme too.
- **A setting that differs** shows as **Mixed**, with what each panel has. Set it once for all of them, or click **Each panel** to set them apart. **Different** at the top lists only these.
- **Changes that ask first**, such as turning on a radio, still ask, for the panels they're about. A panel that can't take a value is left alone, and one that has to restart its app for it says so.

Each panel's own things (its Home Assistant address, its dashboard, its relays) and sign-ins stay on its own Manage page.

**The Shards tab** lists the official shards and which panels have them. Pick one, choose the panels, and click **Install**: each panel downloads it from GitHub, verifies it against Glassworks' hardcoded signing key and SHA-256 (from the bundled catalog or the cached `glassworks.dev` official index), and restarts its app to start it. A shard from a file or a link stays on each panel's own **Shards** page (not exposed over the fleet API).

**Copy settings**, at the bottom of the Settings tab, makes one panel like another: pick a source and a destination to see every setting that differs (*current value → new value*), then copy only the ones you leave checked. A setting that only shows with another one is listed too, and copied in the same step. What you uncheck stays unchecked while the page is open. A difference that turns up later, or a value that changes meanwhile, comes unchecked. Hardware-specific or unsupported options, credentials, and each panel's Home Assistant URL are never copied. If a panel that dims its screen when idle is copied to one that can't (Glassworks 1.2.0 or older), the other panel's sleep settings stay as they are, and the page says so. That works when you copy from a panel on 1.3.0 or newer.

Panels on an older Glassworks still list, open and copy. Update them to get the rest.

### What a picture of the screen leaves out

A picture shows the dashboard and what the panel draws over it. It never shows the panel's settings menu, its setup, a QR code, or a 6-digit panel code: those prove that someone is standing at the panel. While one of the first three is open, the panel gives no picture and says why.

Home Assistant administrators can request a picture. So can API clients, including MCP clients, if you grant them the `screen` permission. That permission doesn’t let them control the screen. The panel makes it when asked, keeps no copy, and writes who asked in its Log. Your dashboard may show camera images or who's home, and the picture crosses your network over plain HTTP like the rest of Manage.

### How cross-panel security works

No panel blindly trusts another panel. Instead, your browser sends your Home Assistant administrator token directly to each target panel over your LAN, and each target panel independently validates that token with its own Home Assistant instance (caching valid checks for 1 minute and rate-limiting requests). Before sending a token to any device, **All panels** confirms the device's address is on your local network and verifies its unauthenticated `/manage/api/hello` response matches the model Home Assistant expects.

Because `hello` only filters by model name and traffic runs over plain HTTP on your LAN, only adopt ESPHome devices you recognize and only use **All panels** on a trusted network. Sign out or close the tab when finished.

**Developer endpoints:** See the [Local Manage API](manage-api.md) guide for the full client contract, scoped per-client enrollment, capability inspection, change previews, idempotent retries, and redacted diagnostics. Existing endpoints (`GET`/`POST /manage/api/settings`, `GET /manage/api/health`, `GET /manage/api/backup`, `POST /manage/api/screen`, `POST /manage/api/identify`, `POST /manage/api/action` with `reload`, `restart`, `reboot`, `update`, `install`, `install-frame`, `open-setup`, `close-setup`, `POST /manage/api/shards`, `POST /manage/ha/token`, and `GET /manage/api/hello`) remain fully backwards-compatible. Factory reset, third-party shard uploads, Network ADB, and Wi-Fi credentials are intentionally Manage-UI-only and not exposed on `/manage/api/`. All API endpoints allow CORS `*` and ignore cookies so cross-origin web pages cannot act on your Manage session.
