# SONOFF NSPanel Pro 120 frame changelog

The NSPanel Pro 120's frame version covers the parts of the panel Glassworks owns outside the app: the shared frame
agent and scripts, this frame's first boot, and the boot animation. It counts separately from the app's version. A
release is tagged `frames/sonoff-nspanel-pro-120/v<version>` and carries a hybrid-signed frame bundle
([docs/releasing.md](../../docs/releasing.md)). Its section here is the release notes, and its first line is what Home
Assistant's Frame update card shows. Boot images from frame 0.2.0 on carry the verifier and keyring that install it.

## [Unreleased]

## [0.3.0] - 2026-12-13

**USB and Network ADB can be managed from Manage → Security.**

### Added
- **Approve or remove ADB computers from Manage → Security,** over USB or the network. On Android 8.1 the frame agent
  uses the system's own USB debugging approval, and approved keys don't time out after 7 days.
- **Network ADB, when you turn it on.** The agent opens ADB on port 5556 only while key authentication is on, closes
  it when the time you picked runs out (also across a restart), and keeps it closed otherwise. Port 5555 stays
  blocked.

### Fixed
- **Computers you approve for ADB stay approved.** The agent now sets the ADB key folder's owner and permissions as
  Android expects, not only the key file's.

## [0.2.0] - 2026-12-12

First signed frame bundle for the SONOFF NSPanel Pro 120, adding Zigbee coordinator mode over TCP and the radio firewall.

### Added
- **Zigbee coordinator mode over TCP (`radio-mode`, `radio-firewall`):** Adds `services/radio.sh` and `bin/glassworks_serial_bridge` (`aarch64`, 115200 8N1 XON/XOFF on `/dev/ttyS5`), pauses SONOFF's `guard_process.sh` and stops `zgateway` only when `zigbee_tcp` is selected, copies `/data/vendor/siliconlabs_host` and holds the bridge on `127.0.0.1:6638` until the app hands over a coordinator backup, then opens `:6638` behind the `GWRADIO` iptables firewall. Switching back to `off` resumes SONOFF's stack.
