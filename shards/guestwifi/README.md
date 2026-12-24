# Guest Wi-Fi

Shows a QR code on the panel that guests scan to join your Wi-Fi. For Glassworks on Android 8 and later. It uses nothing: no network, no microphone, no camera.

It's also the reference for **secrets**: [`GuestWifiShard`](src/main/kotlin/dev/glassworks/shard/guestwifi/GuestWifiShard.kt) keeps the password sealed with the panel's key.

## Set it up

1. Install it and turn it on under **Shards**.
2. Under **Shards → Guest Wi-Fi**, enter the network's name and its password. Leave the password empty for an open network.
3. Press **Show** to see it on the panel.

Home Assistant gets one button, **Show guest Wi-Fi**. Put it on the dashboard, or press it when the doorbell rings. The code stays up for two minutes.

## Who can read the password

Anyone who can scan the code can, because that's what it's for, so use a guest network. The password isn't an entity, isn't in the log, and neither the panel nor Manage shows it again. It's readable on the card only if you turn on **Show the password too**.
