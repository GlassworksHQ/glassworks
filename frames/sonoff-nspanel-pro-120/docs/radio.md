# Zigbee and Thread on the SONOFF NSPanel Pro 120

**Experimental on stock 4.5.3.** Choose one role in Settings → Radio or the Home Assistant **Radio mode** select. A role change can reprogram the radio. Keep power connected until **Radio status** finishes. Before switching away from a coordinator, save a current ZHA or Zigbee2MQTT backup. If asked, confirm it on the panel under **Coordinator backup**. The automatic loopback backup alone does not authorize a switch.

The signed frame bundle adds the new roles. Earlier agents and stock 3.x retain Off and Zigbee coordinator. See the [S1 rationale](../../aqara-s1-plus/docs/radio.md) for avoiding multi-PAN. This frame has one UART owner and one protocol at a time.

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

## Hardware and firmware

The 120's SM-044 module connects USART0 to `/dev/ttyS5`, TX PD01, RX PD00, CTS PC03, RTS PC04. The tested transfers use 115200 8N1 without flow control. Stock 3.x used XON/XOFF. See [hardware](../research/hardware.md) and [stock 4.x](../research/firmware-4x.md).

| Image | SHA-256 | Origin |
|---|---|---|
| SONOFF EZSP v14, 8.0.2 build 397 | `0ee98695d91a824e36a68d29153fe592fffa081af9c7177a6f30a7bb8d00388e` | Device only, `/oem/firmware/ncp-uart-hw_nspanelpro86-120_v8.0.2.0.gbl` |
| OpenThread 3.1.1.1 GitHub-fb274efe6 | `366863af322badb52d5735638491d940aa07b6859eaba57031cadbe561cf94fe` | [RCP manifest](../tools/radio/ns120_none.yaml), 97,388 bytes |
| EmberZNet router 9.1.1 GA build 0 | `a334794f92acaf00991cfbe3cbaa8c6c0ad62cbe58fc7faa3cee67ce6ce4d6c1` | [Router manifest](../tools/radio/ns120_router.yaml), 313,292 bytes |

**Read offline.** The NCP's NVM3 configuration points to 32 KiB at `[0xb6000,0xbe000)`, consistent with the 768 KiB EFR32MG21A020F768IM32. Both Glassworks manifests deliberately target F512 to cap the application at the first 512 KiB. Router code begins at 0x4238 and ends below 0x50700. Its 32 KiB NVM3 store occupies `[0x76000,0x7e000)`. The upstream router's startup reset therefore operates on its own store, separate from SONOFF's. The RCP disables default NVM3 initialization and NVM-backed bootloader fault handling. Returning to coordinator mode should find the original network intact.

## Switching and recovery

The [supervisor](../tools/root/glassworks_modes.sh) stops the previous host, stops SONOFF's app, checks UART ownership and restricts the port. It snapshots the rollback and requested images into private RAM and checks both hashes. It probes the application before writing. Moving between Thread roles reuses the RCP.

Leaving the NCP requires a fresh, mode-specific backup confirmation or an explicit empty-network result. After an ASH reset, `networkState` alone can be misleading. The helper requires `networkInit` to report not joined and then `networkState` to report no network. Uncertain state prompts for confirmation. The app's single-use confirmation expires after two minutes.

Before entering Gecko, the agent persists a recovery marker. The [native tool](../tools/radio/radio-tool.c) requests EZSP `launchStandaloneBootloader` mode 1, Spinel RESET reason 3, or router `bootloader reboot`. Gecko 2.5.2 must answer before XMODEM-CRC. Each upload needs the completion message and menu, then Run and a matching application probe. On failure the supervisor makes one recovery attempt with the verified NCP if it can reach Gecko. A successful fallback still reports a failed switch. Select Off before Undo or downgrading the frame, and wait for `ok off`.

**No SWD read-back.** An application probe checks the running version, not every flash byte. A silent application with no reachable menu has no proven software recovery. Neither GPIO reset nor a bootloader strap is used here. Do not substitute another GBL, including the untested high-speed RCP.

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

**Read, untested on a joined router.** The host sends `plugin network-steering start 0` and `network leave`. It reads only the node type and network state from `info`. It discards identifiers and keys.

## Builds and checks

Run `tools/radio/build.sh OUT` from the frame directory. The [builder](../tools/radio/build.sh) pins Nabu Casa's source and image, Simplicity SDK 2026.6.1, GCC 14.2.1.20241119 and the build timestamp. The unmodified router project retains router_nvram_reset, eui64_unique, beacon_filter and bootloader_cli. Its generated HFXO configuration is 38.4 MHz with CTUNE 140 fallback. The [arm64 OTBR build](../tools/radio/build-otbr.sh) follows S1's pinned REST profile and uses `spinel+hdlc+uart:///dev/ttyS5?uart-baudrate=115200` without CPC. The signed frame bundle includes both application images. The NCP stays on the panel.

**Untested on Android 8.1.** Verify the integrated switch and rollback, coordinator backup with a joined v14 network, real router join and leave, and both Thread roles before merge. Check `/dev/tun`, IPv6 forwarding, Wi-Fi RA acceptance, netd's actual route tables and policy priorities, multicast discovery, bidirectional traffic, Wi-Fi reconnect, reboot, firewall denial from another host, and cleanup on Off. The agent discovers tables on each pass and saves the previous forwarding and RA settings. Android 8.1 kernel and netd behavior may differ from the S1.
