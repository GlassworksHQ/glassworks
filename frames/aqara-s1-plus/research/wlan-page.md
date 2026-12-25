---
topic: android
evidence: verified
---

# Aqara's WLAN page: what it does to the saved networks

**Status (2026-12-25): working; don't open the page.** The WLAN page of Aqara's own settings app (`com.lumi.settings`)
forgets every saved Wi-Fi network but the connected one as soon as it opens, and **Connect** on it drops that one too,
before the new network is up. Glassworks' **Network** page keeps both.

Device: Aqara Panel Hub S1 Plus (Android 10), Glassworks 1.2.0 and a signed test build of the Wi-Fi change (#778,
`e1a992cf04`). Tools: adb, `dumpsys wifi`, Android's log, the saved networks' file read as root. A is the usual network, B a
second one from the same router; no names or passwords are written down here.

## Question

A Wi-Fi change with a way back (#660) relies on the old network staying saved. The S1 has no Android settings, so Aqara's
page is the only one on the panel besides ours. Can people use it to forget one network, or to change Wi-Fi?

## How we got here

By accident. The page was opened during #778's test to forget B, and A, the network to go back to, was gone. So its
effect was looked up in Android's log, and the third opening was planned with that known.

## What we tried

1. **Opening the page, twice** (2026-12-25, verified). In Android's log at 01:47:33 and 01:48:47: every saved network but
   the connected one was removed as the page opened. Nobody pressed Forget.
2. **Adding A back with Glassworks' Network page, from B** (2026-12-25, verified). It worked, with the same security,
   priority, IP settings, MAC setting and address. Two fields differed: Aqara's page saves a network as hidden though its
   name is broadcast, and the system had made that entry, not the app.
3. **Adding A back on Aqara's page, from B** (2026-12-25, verified). Opening it kept B, the connected one. B was removed the
   moment Connect was pressed, 13 seconds before A was up. All fields were as before the test.
4. **A plain reboot with an entry that isn't marked hidden** (2026-12-25, verified). The panel still found A.

## Result

| On Aqara's WLAN page | Saved networks after it |
|---|---|
| Opened | Only the connected one |
| Connect to another | Only the new one, already before it is up |

So a mistyped password there can leave the panel with no working network (follows from 3, not tried). The app therefore
sends only a panel that was never online there, warns on the *Aqara settings* row, and the docs say the same.

An entry the page made belongs to Android's system. Android 10 lets an app select such a network, but not change, switch off or
forget it (`WifiConfigManager.canModifyNetwork`, read in AOSP `android10-release`).

## How to reproduce

Not on a panel nobody is at. With two networks saved and USB connected: `adb shell dumpsys wifi`, open Aqara's settings >
Network > WLAN, and read it again.
