# Zigbee and Thread on the SONOFF NSPanel Pro 120

**Beta.** Choose one role in Settings → Radio or the Home Assistant **Radio mode** select. A role change can reprogram the radio. Keep power connected until **Radio status** finishes. Before switching away from a coordinator, save a current ZHA or Zigbee2MQTT backup. If asked, confirm it on the panel under **Coordinator backup**. The automatic loopback backup alone does not authorize a switch.

Frame 0.5.0 needs SONOFF's NCP GBL in `/oem/firmware/` to switch back. Stock 4.x has it. Stock 3.x lacks it and uses a separate `zgateway` process, so 3.x and earlier agents retain Off and Zigbee coordinator only. Panel testing used 4.5.3. See the [S1 rationale](../../aqara-s1-plus/docs/radio.md) for avoiding multi-PAN. This frame has one UART owner and one protocol at a time.

![Role picker with the signed frame bundle](radio-after.png)

## Services per mode

| Mode | Radio application | What runs on Android |
|---|---|---|
| Off (default) | SONOFF NCP | Stops our hosts and removes our rules. Returns the NCP before releasing the UART. On 4.x the normal vendor app policy still applies. |
| Zigbee coordinator (TCP) | SONOFF NCP | EZSP bridge on port 6638. Select EZSP in ZHA and use a path like `socket://192.0.2.20:6638`. |
| Zigbee router (repeater) | EmberZNet router | Open joining in ZHA or Zigbee2MQTT, then press **Join Zigbee network**. **Leave Zigbee network** requests departure. Check status for the actual result. |
| Thread border router | OpenThread RCP | OTBR on `wpan0` with `wlan0` as backbone. Use HA's OpenThread Border Router integration with a URL like `http://192.0.2.20:8081`. |
| Thread router (repeater) | Same RCP | No backbone. REST listens on loopback. Use **Get it from Home Assistant** or supply an active dataset. A child can become a router after joining. |

The router stores Thread settings separately from the border router. **Leave Thread network** deletes the router's dataset and settings. Off keeps them. The panel never publishes the dataset. HA and the border router need IPv6 and multicast on the same LAN. The existing radio firewall applies to EZSP and the border router's REST API. REST can reveal network credentials. Keep the default HA-only policy.

**Keep all border routers for one Thread network on the same infrastructure link (the same VLAN).** On separate VLANs, both routers advertised the same on-link prefix derived from the extended PAN ID. The panel sent replies out the wrong link and every probe failed. An mDNS reflector made the service visible across VLANs but could not fix the return route.

## SONOFF services on stock 4.x

While Glassworks is HOME, the radio supervisor asks Termux runit to stop SONOFF’s `cube` Zigbee bridge and its `mosquitto` broker, including in Off. The agent runs `sv` as the Termux user and requires confirmation that `cube` is down before claiming the UART. It leaves `ssh-agent` and `sshd` alone. If runit is still starting, the supervisor retries.

Select Off and wait for `ok off` before Undo or setting `persist.glassworks.vendor_app=running`. Both the opt-out and a change away from Glassworks HOME release the services. Kiln restores eWeLink HOME before removing Glassworks. The supervisor asks runit to start the broker and bridge again, and records its changes only in RAM. No Termux startup files change, so a stock reboot also starts the services normally.

## Hardware and firmware

The 120's SM-044 module connects USART0 to `/dev/ttyS5`, TX PD01, RX PD00, CTS PC03, RTS PC04. The tested transfers use 115200 8N1 without flow control. Stock 3.x used XON/XOFF. See [hardware](../research/hardware.md) and [stock 4.x](../research/firmware-4x.md).

| Image | SHA-256 | Origin |
|---|---|---|
| SONOFF EZSP v14, 8.0.2 build 397 | `0ee98695d91a824e36a68d29153fe592fffa081af9c7177a6f30a7bb8d00388e` | Device only, `/oem/firmware/ncp-uart-hw_nspanelpro86-120_v8.0.2.0.gbl` |
| OpenThread 3.1.1.1 GitHub-fb274efe6 | `366863af322badb52d5735638491d940aa07b6859eaba57031cadbe561cf94fe` | [RCP manifest](../tools/radio/ns120_none.yaml), 97,388 bytes |
| EmberZNet router 9.1.1 GA build 0 | `5e7d1c8f614517c4a8031e623205e754cca6054383f99e2bf29891364542ce77` | [Router manifest](../tools/radio/ns120_router.yaml), 313,292 bytes |

**Read offline.** The NCP's NVM3 configuration points to 32 KiB at `[0xb6000,0xbe000)`, consistent with the 768 KiB EFR32MG21A020F768IM32. Both Glassworks manifests deliberately target F512 to cap the application at the first 512 KiB. Router code begins at 0x4238 and ends below 0x50700. Its 32 KiB NVM3 store occupies `[0x76000,0x7e000)`. The upstream router's startup reset therefore operates on its own store, separate from SONOFF's. The RCP disables default NVM3 initialization and NVM-backed bootloader fault handling. Returning to coordinator mode should find the original network intact.

## Switching and recovery

On the first switch, the [supervisor](../tools/root/glassworks_modes.sh) requires one `/oem/firmware/ncp-uart-hw_nspanelpro86-120_*.gbl`. The [native validator](../tools/radio/radio-tool.c) checks a plain GBL3 application, its end CRC and ordered program ranges from `0x4000` to below `0xb6000`. It rejects bootloader, secure element and unsupported tags. The NCP digest above identifies the bench image. Each panel keeps its own verified copy and SHA-256 in the root-only radio directory. Recovery uses that copy even if the OEM file changes or disappears.

The supervisor stops the previous host and stages the rollback and requested images in private RAM. It checks both digests, parses both GBL3 images and verifies their end CRCs before stopping SONOFF's app or reserving the UART. It rechecks the corresponding hash immediately before each upload. It probes the application before writing. Moving between Thread roles reuses the RCP.

Leaving the NCP requires a fresh, mode-specific backup confirmation or an explicit empty-network result. After an ASH reset, `networkState` alone can be misleading. The helper requires `networkInit` to report not joined and then `networkState` to report no network. Uncertain state prompts for confirmation. The app's single-use confirmation expires after two minutes.

Before entering Gecko, the agent persists a recovery marker. The [native tool](../tools/radio/radio-tool.c) checks the bootloader while the current application can still answer. It reads the major version from the SONOFF NCP with EZSP `getStandaloneBootloaderVersionPlatMicroPhy` (0x91) or from the router with `bootloader info`. If it cannot confirm Gecko 2.x, it refuses the switch before sending `launchStandaloneBootloader` mode 1 or `bootloader reboot`. The RCP has no equivalent query in our Spinel interface. The tool requires the known RCP version to answer before sending Spinel RESET reason 3.

**Only Gecko 2.5.2 has been tested on hardware.** It prints `v2.05.02`. Accepting other 2.x versions is a judgment call based on the stable UART/XMODEM menu and GBL3 format across 2.x. The tool requires a Gecko 2.x banner, the upload and run options, and the bootloader prompt. If Gecko refuses an image because it requires signing or encryption, or because a larger bootloader leaves too little room, we expect Gecko to remain reachable for recovery.

Each XMODEM-CRC upload needs the completion message and menu, then Run and a matching application probe. If entry fails before upload, the supervisor first tries Run and checks for the previous application. If Gecko still answers instead, it can restore the verified NCP. After a possible partial upload, it cancels the transfer and checks the radio before attempting rollback. A successful fallback still reports a failed switch. Select Off before Undo or downgrading the frame, and wait for `ok off`.

**No flash read-back.** The standalone Gecko UART menu has no flash read command. Gecko checks the GBL CRC during upload. After Run, the supervisor requires the expected version from EZSP, Spinel or the router CLI. This verifies the running application but cannot establish a byte-for-byte flash match. A silent application with no reachable menu has no proven software recovery. Neither GPIO reset nor a bootloader strap is used here. Do not substitute another GBL, including the untested high-speed RCP.

## Bench evidence, 2026-12-15

**Verified on one stock 4.5.3 panel by the maintainer, using bench tooling.** No SWD. The original NCP entered Gecko with mode 1. Mode 0 was ignored. The no-flow RCP uploaded in about 18 seconds, answered Spinel and returned to Gecko on reset reason 3. SONOFF's NCP ran again. See [the RCP bench report](https://github.com/GlassworksHQ/glassworks/pull/2653).

The router upload took 48 seconds. The menu returned and Run produced the `zigbee_router>` prompt. Redacted observations follow.

```text
version             stack ver. [9.1.1 GA build 0]
bootloader info     Gecko Bootloader v2.05.02
info                nodeType unknown, network state 00, primary nwk nodeType 0x02
bootloader reboot   Gecko menu (twice)
```

The maintainer formed a temporary coordinator network with bellows and zigpy and compared a private fingerprint of network identifiers, key, channel and type before and after the router round trip. The router reported state 00. The restored NCP matched the original fingerprint. After `leaveNetwork`, `networkState` reported NO_NETWORK. Stale tokens can remain until the next form. Teardown confirmed EZSP 8.0.2 build 397, UART unowned, SONOFF app stopped and `ok off`.

### Real Home Assistant component tests

[Verified by the maintainer](https://github.com/GlassworksHQ/glassworks/pull/2661#issuecomment-7759059185) on stock 4.5.3 with Glassworks 0.4.0 and Home Assistant 2026.12.2. The maintainer switched firmware from a Mac over the serial bridge and ran the static OpenThread tools manually as root.

- **Coordinator.** Over TCP, bellows and zigpy formed a temporary network, opened joining for 60 seconds, scanned energy, backed up the network and recovered it after restart. HA already had a ZHA coordinator, so this test used ZHA's stack directly.
- **Zigbee router.** With ZHA permit open, `plugin network-steering start 0` joined the real network. ZHA interviewed the router and exposed Identify. The maintainer ran `network leave` and removed it from ZHA. A follow-up panel test of the renamed build showed **Glassworks NSPanel Pro 120 router** in ZHA.
- **Thread router.** With auto-attach disabled and the dataset from HA's OTBR, `ifconfig up` and `thread start` produced a child, then a router after about 50 seconds. The router table populated.
- **Thread border router.** On the same VLAN as HA's OTBR, `br state` reported running. The panel published a route, saw the peer border router and shared its favored on-link prefix. SRP, REST and `_meshcop._udp` discovery worked. A Mac reached the panel's Thread address with no packet loss. This run did not isolate forwarding through the panel, which was confirmed later (below). A reflector retained stale records after SIGTERM.

The supervisor now requires a `Done` response to each of `srp server disable`, `br disable`, `thread stop` and `ifconfig down` before sending SIGTERM. An unconfirmed shutdown or failed IPv6 rule deletion keeps cleanup pending for the next pass. If OTBR exits unexpectedly, the supervisor retries after 5, 15 and 60 seconds. After three failed restarts, switch Off and back to retry. A minute of healthy operation resets the retry budget.

## Builds and checks

Run `tools/radio/build.sh OUT` from the frame directory. The [builder](../tools/radio/build.sh) pins Nabu Casa's source and image, Simplicity SDK 2026.6.1, GCC 14.2.1.20241119 and the build timestamp. The [ZAP override](../tools/radio/config/zcl/zcl_config.zap) changes only the Basic cluster manufacturer and model. The router retains router_nvram_reset, eui64_unique, beacon_filter and bootloader_cli. Its generated HFXO configuration is 38.4 MHz with CTUNE 140 fallback. The [arm64 OTBR build](../tools/radio/build-otbr.sh) follows S1's pinned REST profile and uses `spinel+hdlc+uart:///dev/ttyS5?uart-baudrate=115200` without CPC. Kiln and the signed frame bundle include both application images. The NCP stays on the panel.

**Verified with the integrated supervisor (2026-12-16),** on a stock 4.5.3 panel installed through Kiln ([test notes](https://github.com/GlassworksHQ/glassworks/pull/2835)). The panel switched through every role and back to the coordinator:

- **Thread router:** took the dataset through the panel's QR page and came up as `router`.
- **Thread border router:** `ok thread: REST :8081, waiting for Home Assistant to add this border router`.
- **Zigbee router:** flashed and reported `not joined`.
- **Zigbee coordinator:** SONOFF's NCP restored, `ok zigbee_tcp: EZSP on tcp:6638`.

**Forwarding through the border router works** on a panel, tested by the maintainer (reported 2026-12-24).

**Still untested on the panel.** The backup question when leaving a coordinator network that is in use, recovery from a failed switch, and a reboot in each role. Also check netd rules, Wi-Fi reconnect, firewall denial from another host, mDNS goodbyes and restoration of forwarding and RA settings.
