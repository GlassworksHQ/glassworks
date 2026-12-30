# SONOFF NSPanel Pro 120 frame changelog

The NSPanel Pro 120's frame version covers the parts of the panel Glassworks owns outside the app: the shared frame
agent and scripts, this frame's first boot, and the boot animation. It counts separately from the app's version. A
release is tagged `frames/sonoff-nspanel-pro-120/v<version>` and carries a hybrid-signed frame bundle
([docs/releasing.md](../../docs/releasing.md)). Its section here is the release notes, and its first line is what Home
Assistant's Frame update card shows. Boot images from frame 0.2.0 on carry the verifier and keyring that install it.

## [Unreleased]

## [0.5.2] - 2026-12-30

**Computers you approve for ADB in Manage stay approved.**

### Fixed
- **Computers you approve for ADB in Manage stay approved.** The frame agent now repairs the permissions of Android's key
  folder each time it starts and each time it saves an approval, so an approval isn't lost after a restart. (#2336)

### Changed
- **The tool that switches the radio between its modes is updated.** The radio firmware itself is the same as in 0.5.1.
  (#3450)

## [0.5.1] - 2026-12-16

**Radio role switches no longer stall, Glassworks comes back after a blank screen, and Thread shows when it’s waiting for Home Assistant.**

### Fixed
- **Switching radio roles on stock 4.5.3 no longer stalls in the radio’s bootloader.** SONOFF’s competing Zigbee services pause while Glassworks is the home screen. (#2772)
- **Glassworks is the home screen again after it crashes.** (#2767)
- **Glassworks recovers from a blank screen after stopping SONOFF’s app without interrupting Settings or other apps.** (#2835)
- **The Thread border router shows when it’s waiting for Home Assistant and reports a lost mesh route after joining.** (#2835)

## [0.5.0] - 2026-12-15

**Experimental Zigbee repeater and Thread roles on stock 4.x, SONOFF's app no longer updates the panel, and apps no longer get root without asking.**

### Added
- **The signed frame bundle can switch between three radio images on stock 4.x with SONOFF’s rollback GBL.** Experimental roles check the rollback image first and return to SONOFF firmware on Off.
- **SONOFF's app stays stopped while Glassworks is your home screen.** It downloads SONOFF's firmware updates by itself
  (about 315 MB for 4.5.3 to 4.10.0) and offers to install them. The frame agent stops it and removes packages it already
  downloaded. Set `persist.glassworks.vendor_app` to `running` to leave it alone. It's never touched while SONOFF's app is
  the home screen, so Undo works as before.

### Changed
- **The startup logo and device name are larger on the portrait display.**

### Fixed
- **Apps on the panel can no longer get root without asking.** Stock firmware runs SONOFF's `daemonsu`, which hands root
  to any app. The frame agent ends it once SONOFF's boot accounting is done.
- **Zigbee over TCP on stock 4.x.** 4.x has no `zgateway`: its Zigbee stack runs inside SONOFF's app, so Zigbee over TCP
  now stops that app instead, and switching back to Off no longer waits for a `zgateway` that never comes.

## [0.3.0] - 2026-12-13

**USB and Network ADB can be managed from Manage → Security.**

### Added
- **Approve or remove ADB computers from Manage → Security,** over USB or the network. On Android 8.1 the frame agent
  uses the system's own USB debugging approval, and approved keys don't time out after 7 days.
- **Network ADB, when you turn it on.** The agent opens ADB on port 5556 only while key authentication is on, closes
  it when the time you picked runs out (also across a restart), and keeps it closed otherwise. Port 5555 stays
  blocked.

## [0.2.0] - 2026-12-12

First signed frame bundle for the SONOFF NSPanel Pro 120, adding Zigbee coordinator mode over TCP and the radio firewall.

### Added
- **Zigbee coordinator mode over TCP (`radio-mode`, `radio-firewall`):** Adds `services/radio.sh` and `bin/glassworks_serial_bridge` (`aarch64`, 115200 8N1 XON/XOFF on `/dev/ttyS5`), pauses SONOFF's `guard_process.sh` and stops `zgateway` only when `zigbee_tcp` is selected, copies `/data/vendor/siliconlabs_host` and holds the bridge on `127.0.0.1:6638` until the app hands over a coordinator backup, then opens `:6638` behind the `GWRADIO` iptables firewall. Switching back to `off` resumes SONOFF's stack.
