// The files ../../tools/root/patch-boot-magisk.sh adds to the ramdisk after Magisk's own patch, with the
// same paths, modes and pre-flight checks. Core frame-agent/ entries come from frameAgentOverlay(); this
// file appends only the S1's radio binaries and netwatch service.

import { frameAgentOverlay, type OverlayFile } from '@glassworks/bootpatch';

export interface S1OverlayInputs {
  rc: Uint8Array;             // ../../tools/root/glassworks.rc (the init service slots)
  frameSh: Uint8Array;        // ../../tools/root/glassworks_frame.sh (frame config)
  loaderSh: Uint8Array;       // ../../../../frame-agent/glassworks_loader.sh
  verify: Uint8Array;         // ../../tools/root/out/s1kiosk_verify (frame-agent/verify/build.sh --pq)
  bundlePub: Uint8Array;      // ../../tools/root/glassworks_bundle.pub (bundle signing key, public half)
  bundleKeys: Uint8Array;     // ../../../../frame-agent/glassworks_bundle.keys (the hybrid keyring, #1430)
  /** adb authorized_keys line(s) ('QAAAA... name\n'), or empty (ADB_PUBKEY=none). */
  adbKeys: Uint8Array;
  agentLibSh: Uint8Array;     // ../../../../frame-agent/glassworks_agent_lib.sh
  agentSh: Uint8Array;        // ../../tools/radio/glassworks_agent.sh
  otbrAgent: Uint8Array;      // ../../tools/radio/out/otbr-agent
  otCtl: Uint8Array;          // ../../tools/radio/out/ot-ctl
  firstbootSh: Uint8Array;    // ../../../../frame-agent/glassworks_firstboot.sh
  netwatchSh: Uint8Array;     // ../../tools/root/glassworks_netwatch.sh
  updateSh: Uint8Array;       // ../../../../frame-agent/glassworks_update.sh
  /** lib/armeabi-v7a/libbusybox.so from the Magisk APK (`magiskBusybox(magiskApk)`): Magisk loads no module without it. */
  magiskBusybox: Uint8Array;
  /** Boot animation (all entries STORED), mounted by the loader; omit for stock. */
  bootAnimation?: Uint8Array;
}

/** The exact OverlayFile list patch-boot-magisk.sh adds. Throws where the script would exit 1. */
export function s1Overlay(i: S1OverlayInputs): OverlayFile[] {
  return frameAgentOverlay({
    rc: i.rc,
    frameSh: i.frameSh,
    loaderSh: i.loaderSh,
    verify: i.verify,
    bundlePub: i.bundlePub,
    bundleKeys: i.bundleKeys,
    adbKeys: i.adbKeys,
    agentLibSh: i.agentLibSh,
    agentSh: i.agentSh,
    firstbootSh: i.firstbootSh,
    updateSh: i.updateSh,
    magiskBusybox: i.magiskBusybox,
    bootAnimation: i.bootAnimation,
    execMode: 0o700,
    alwaysIncludeAdbKeys: true,
    extra: [
      { path: 'overlay.d/sbin/otbr-agent', mode: 0o700, data: i.otbrAgent },
      { path: 'overlay.d/sbin/ot-ctl', mode: 0o700, data: i.otCtl },
      { path: 'overlay.d/sbin/glassworks_netwatch.sh', mode: 0o700, data: i.netwatchSh },
    ],
  });
}
