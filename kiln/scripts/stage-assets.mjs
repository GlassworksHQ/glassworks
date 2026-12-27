#!/usr/bin/env node
// Copies the installer's pinned blobs into kiln/public/assets/blobs/ and writes
// kiln/public/assets/manifest.json ({ name, path, sha256, size, license, source }). The browser
// checks every blob against that SHA-256 before using it (src/assets/assets.ts).
//
//   node scripts/stage-assets.mjs            (from kiln/; npm run stage)
//   node scripts/stage-assets.mjs --out apps/kiln/public/assets   (the Next.js app; relative to kiln/)
//
// Env overrides: UBOOT_BUILD (default ~/src/u-boot-s1/build-s1), MAGISK_APK
// (default ~/src/magisk/Magisk-v31.1.apk), KIOSK_APK (default the app's debug build; not with --remote),
// KEYBOARD_APK (optional; Simple Keyboard, Apache-2.0).
//
// Nothing device-specific is staged: no backups, no Aqara binaries, no keys. public/assets/blobs is
// gitignored.
//
// Kiln is redeployed only when one of its inputs changes on main. If you add a repo file here, add it
// to KILN in tools/ci/web_deploy.py too.
import { createHash } from 'node:crypto';
import { existsSync, mkdirSync, readdirSync, readFileSync, rmSync, statSync, writeFileSync } from 'node:fs';
import { homedir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const WEB = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const REPO = resolve(WEB, '..');
const outArg = process.argv.indexOf('--out');
const OUT = outArg > 0 ? resolve(WEB, process.argv[outArg + 1]) : join(WEB, 'public/assets');
const env = (k, d) => process.env[k] || d;
const UBOOT = env('UBOOT_BUILD', join(homedir(), 'src/u-boot-s1/build-s1'));
const MAGISK = env('MAGISK_APK', join(homedir(), 'src/magisk/Magisk-v31.1.apk'));
const MAGISK_SHA256 = '89cefac0a318afa39fb3880c45c87b036c05bc1ebf02a7a715b7f8d7c26ac6e7';
const KIOSK = env('KIOSK_APK', join(REPO, 'frames/aqara-s1-plus/android/build/outputs/apk/debug/kiosk-debug.apk'));
const XL_APK = env('XL_APK', join(REPO, 'frames/shelly-wall-display-xl/android/build/outputs/apk/debug/shelly-xl-debug.apk'));
const X1I_APK = env('X1I_APK', join(REPO, 'frames/shelly-wall-display-x1i/android/build/outputs/apk/debug/shelly-x1i-debug.apk'));
const X2I_APK = env('X2I_APK', join(REPO, 'frames/shelly-wall-display-x2i/android/build/outputs/apk/debug/shelly-x2i-debug.apk'));
const NSPANEL_APK = env('NSPANEL_APK', join(REPO, 'frames/sonoff-nspanel-pro-120/android/build/outputs/apk/debug/nspanel-pro-120-debug.apk'));
const apkPath = (envKey, fallback) => {
  const raw = process.env[envKey]?.trim();
  if (!raw) return fallback;
  const full = resolve(raw);
  // eslint-disable-next-line security/detect-non-literal-fs-filename -- developer-only local build override, checked to be an existing .apk file
  if (!full.endsWith('.apk') || !existsSync(full) || !statSync(full).isFile()) {
    throw new Error(`${envKey} must point to an existing .apk file: ${raw}`);
  }
  return full;
};
const GEN2_APK = apkPath('GEN2_APK', join(REPO, 'frames/sonoff-nspanel-pro-gen2/android/build/outputs/apk/debug/nspanel-pro-gen2-debug.apk'));
const VTH_APK = apkPath('VTH_APK', join(REPO, 'frames/dahua-vth5341g/android/build/outputs/apk/debug/dahua-vth5341g-debug.apk'));
const PX30_DDR = env('PX30_DDR', join(homedir(), 'src/rkbin/bin/rk33/px30_ddr_333MHz_v2.12.bin'));
const PX30_USBPLUG = env('PX30_USBPLUG', join(homedir(), 'src/rkbin/bin/rk33/px30_usbplug_v1.42.bin'));
const MIRROR11_APK = env('MIRROR11_APK', join(REPO, 'frames/generic-android/android/build/outputs/apk/debug/generic-android-debug.apk'));
const KEYBOARD = process.env.KEYBOARD_APK;

const repo = (p) => join(REPO, p);
const SRC = 'https://github.com/GlassworksHQ/glassworks';
const assets = [
  { name: 'uboot-spl', file: join(UBOOT, 'u-boot-sunxi-with-spl.bin'), license: 'GPL-2.0-or-later', source: `${SRC}/tree/main/frames/aqara-s1-plus/tools/fel/uboot (U-Boot + our patches)` },
  { name: 'uboot', file: join(UBOOT, 'u-boot.bin'), license: 'GPL-2.0-or-later', source: `${SRC}/tree/main/frames/aqara-s1-plus/tools/fel/uboot (U-Boot + our patches)` },
  { name: 'magisk', file: MAGISK, sha256: MAGISK_SHA256, license: 'GPL-3.0-only', source: 'https://github.com/topjohnwu/Magisk/releases/tag/v31.1' },
  { name: 'otbr-agent', file: repo('frames/aqara-s1-plus/tools/radio/out/otbr-agent'), license: 'BSD-3-Clause', source: `${SRC}/blob/main/frames/aqara-s1-plus/docs/radio.md (ot-br-posix, built by frames/aqara-s1-plus/tools/radio)` },
  { name: 'ot-ctl', file: repo('frames/aqara-s1-plus/tools/radio/out/ot-ctl'), license: 'BSD-3-Clause', source: `${SRC}/blob/main/frames/aqara-s1-plus/docs/radio.md (ot-br-posix, built by frames/aqara-s1-plus/tools/radio)` },
  // Shared frame agent core (frame-agent/): reused by every rooted frame
  { name: 'loader-sh', file: repo('frame-agent/glassworks_loader.sh'), license: 'MIT', source: `${SRC}/tree/main/frame-agent` },
  { name: 'agent-lib-sh', file: repo('frame-agent/glassworks_agent_lib.sh'), license: 'MIT', source: `${SRC}/tree/main/frame-agent` },
  { name: 'firstboot-sh', file: repo('frame-agent/glassworks_firstboot.sh'), license: 'MIT', source: `${SRC}/tree/main/frame-agent` },
  { name: 'update-sh', file: repo('frame-agent/glassworks_update.sh'), license: 'MIT', source: `${SRC}/tree/main/frame-agent` },
  { name: 'shelly-stargate-lib-sh', file: repo('frame-agent/glassworks_shelly_stargate_lib.sh'), license: 'MIT', source: `${SRC}/tree/main/frame-agent` },
  // Aqara S1 Plus: frame config, init services, agent, netwatch, bundle verifier
  { name: 'rc', file: repo('frames/aqara-s1-plus/tools/root/glassworks.rc'), license: 'MIT', source: SRC },
  { name: 'frame-sh', file: repo('frames/aqara-s1-plus/tools/root/glassworks_frame.sh'), license: 'MIT', source: SRC },
  { name: 'agent-sh', file: repo('frames/aqara-s1-plus/tools/radio/glassworks_agent.sh'), license: 'MIT', source: SRC },
  { name: 'netwatch-sh', file: repo('frames/aqara-s1-plus/tools/root/glassworks_netwatch.sh'), license: 'MIT', source: SRC },
  { name: 'bundle-pub', file: repo('frames/aqara-s1-plus/tools/root/glassworks_bundle.pub'), license: 'MIT', source: SRC },
  { name: 'bundle-keys', file: repo('frame-agent/glassworks_bundle.keys'), license: 'MIT', source: `${SRC}/tree/main/frame-agent` },
  { name: 'verify', file: repo('frames/aqara-s1-plus/tools/root/out/s1kiosk_verify'), license: 'MIT AND BSD-2-Clause', source: `${SRC}/tree/main/frame-agent/verify (glassworks_verify.c --pq: Monocypher 4.0.3 + slhdsa-c + musl, frames/aqara-s1-plus/tools/root/build-verify.sh)` },
  { name: 'bootanimation', file: repo('branding/glass-tile/bootanimation.zip'), license: 'MIT', source: `${SRC}/tree/main/branding/glass-tile` },
  { name: 'bootlogo', file: repo('branding/glass-tile/bootlogo.bmp'), license: 'MIT', source: `${SRC}/tree/main/branding/glass-tile` },
  { name: 'mirror-bootanimation', file: repo('branding/lululemon-mirror/bootanimation.zip'), license: 'MIT', source: `${SRC}/tree/main/branding/lululemon-mirror` },
  // the Mirror's in-place install: the animation's last frame, which it wraps in a one-frame animation the stock one's size
  { name: 'mirror-bootanimation-compact', file: repo('branding/lululemon-mirror/bootanimation-compact.zip'), license: 'MIT', source: `${SRC}/tree/main/branding/lululemon-mirror` },
  { name: 'mirror-settings-overlay', file: repo('frames/lululemon-mirror/overlay/GlassworksSettings.apk'), license: 'MIT', source: `${SRC}/tree/main/frames/lululemon-mirror/overlay` },
  { name: 'mirror-framework-overlay', file: repo('frames/lululemon-mirror/overlay/GlassworksFramework.apk'), license: 'MIT', source: `${SRC}/tree/main/frames/lululemon-mirror/overlay/framework` },
  // the Mirror's in-place install: the MIT stock probe app its stage plants as the setup agent (tools/mirror/stock-probe-app)
  { name: 'mirror-stock-probe-apk', file: repo('tools/mirror/stock-probe-app/prebuilt/stock-probe.apk'), license: 'MIT', source: `${SRC}/tree/main/tools/mirror/stock-probe-app` },
  { name: 'mirror-stock-probe-fiemap', file: repo('tools/mirror/stock-probe-app/prebuilt/libfiemap.so'), license: 'MIT', source: `${SRC}/tree/main/tools/mirror/stock-probe-app` },
  { name: 'mirror-stock-probe-cert', file: repo('tools/mirror/stock-probe-app/prebuilt/cert.hex'), license: 'MIT', source: `${SRC}/tree/main/tools/mirror/stock-probe-app` },
  // Shelly Wall Display XL: frame config, init services, agent, hybrid verifier, boot animation, and Rockchip RSCE bootloader splash
  { name: 'xl-rc', file: repo('frames/shelly-wall-display-xl/tools/root/glassworks.rc'), license: 'MIT', source: SRC },
  { name: 'xl-frame-sh', file: repo('frames/shelly-wall-display-xl/tools/root/glassworks_frame.sh'), license: 'MIT', source: SRC },
  { name: 'xl-agent-sh', file: repo('frames/shelly-wall-display-xl/tools/root/glassworks_agent.sh'), license: 'MIT', source: SRC },
  { name: 'xl-verify', file: repo('frame-agent/verify/out/glassworks_verify-pq-aarch64'), license: 'MIT AND BSD-2-Clause', source: `${SRC}/tree/main/frame-agent/verify (glassworks_verify.c --pq: Monocypher 4.0.3 + slhdsa-c + musl, frame-agent/verify/build.sh --pq --arch aarch64)` },
  { name: 'xl-rro-hotspot-name', file: repo('frames/shelly-wall-display-xl/tools/root/overlays/out/hotspot-name.apk'), license: 'MIT', source: `${SRC}/tree/main/frames/shelly-wall-display-xl/tools/root/overlays/hotspot-name` },
  { name: 'xl-rro-boot-strings', file: repo('frames/shelly-wall-display-xl/tools/root/overlays/out/boot-strings.apk'), license: 'MIT', source: `${SRC}/tree/main/frames/shelly-wall-display-xl/tools/root/overlays/boot-strings` },
  { name: 'xl-bootanimation', file: repo('branding/shelly-wall-display-xl/bootanimation.zip'), license: 'MIT', source: `${SRC}/tree/main/branding/shelly-wall-display-xl` },
  { name: 'xl-splash', file: repo('branding/shelly-wall-display-xl/bootlogo.bmp'), license: 'MIT', source: `${SRC}/tree/main/branding/shelly-wall-display-xl` },
  // Shelly Wall Display X1i: frame config, init services, agent, 720x720 boot animation, and upright RSCE bootloader splash (shares xl-verify and Android 11 xl-rro-* overlays)
  { name: 'x1i-rc', file: repo('frames/shelly-wall-display-x1i/tools/root/glassworks.rc'), license: 'MIT', source: SRC },
  { name: 'x1i-frame-sh', file: repo('frames/shelly-wall-display-x1i/tools/root/glassworks_frame.sh'), license: 'MIT', source: SRC },
  { name: 'x1i-agent-sh', file: repo('frames/shelly-wall-display-x1i/tools/root/glassworks_agent.sh'), license: 'MIT', source: SRC },
  { name: 'x1i-bootanimation', file: repo('branding/shelly-wall-display-x1i/bootanimation.zip'), license: 'MIT', source: `${SRC}/tree/main/branding/shelly-wall-display-x1i` },
  { name: 'x1i-splash', file: repo('branding/shelly-wall-display-x1i/bootlogo.bmp'), license: 'MIT', source: `${SRC}/tree/main/branding/shelly-wall-display-x1i` },
  // Shelly Wall Display X2i: frame config, init services, agent, 1440x720 boot animation, and rotated RSCE bootloader splash (shares xl-verify and Android 11 xl-rro-* overlays)
  { name: 'x2i-rc', file: repo('frames/shelly-wall-display-x2i/tools/root/glassworks.rc'), license: 'MIT', source: SRC },
  { name: 'x2i-frame-sh', file: repo('frames/shelly-wall-display-x2i/tools/root/glassworks_frame.sh'), license: 'MIT', source: SRC },
  { name: 'x2i-agent-sh', file: repo('frames/shelly-wall-display-x2i/tools/root/glassworks_agent.sh'), license: 'MIT', source: SRC },
  { name: 'x2i-bootanimation', file: repo('branding/shelly-wall-display-x2i/bootanimation.zip'), license: 'MIT', source: `${SRC}/tree/main/branding/shelly-wall-display-x2i` },
  { name: 'x2i-splash', file: repo('branding/shelly-wall-display-x2i/bootlogo.bmp'), license: 'MIT', source: `${SRC}/tree/main/branding/shelly-wall-display-x2i` },
  // SONOFF NSPanel Pro 120: frame config, init services, agent, radio bridge, boot animation, and the uncompressed RSCE bootloader splash
  { name: 'ns-rc', file: repo('frames/sonoff-nspanel-pro-120/tools/root/glassworks.rc'), license: 'MIT', source: SRC },
  { name: 'ns-frame-sh', file: repo('frames/sonoff-nspanel-pro-120/tools/root/glassworks_frame.sh'), license: 'MIT', source: SRC },
  { name: 'ns-agent-sh', file: repo('frames/sonoff-nspanel-pro-120/tools/root/glassworks_agent.sh'), license: 'MIT', source: SRC },
  { name: 'ns-radio-sh', file: repo('frames/sonoff-nspanel-pro-120/tools/root/glassworks_radio.sh'), license: 'MIT', source: SRC },
  { name: 'ns-modes-sh', file: repo('frames/sonoff-nspanel-pro-120/tools/root/glassworks_modes.sh'), license: 'MIT', source: SRC },
  { name: 'ns-radio-tool', file: repo('frames/sonoff-nspanel-pro-120/tools/radio/out/radio-tool'), license: 'MIT AND (Apache-2.0 WITH LLVM-exception)', source: SRC },
  { name: 'ns-otbr-agent', file: repo('frames/sonoff-nspanel-pro-120/tools/radio/out/otbr-agent'), license: 'BSD-3-Clause AND MIT AND Apache-2.0 AND (Apache-2.0 WITH LLVM-exception)', source: SRC },
  { name: 'ns-ot-ctl', file: repo('frames/sonoff-nspanel-pro-120/tools/radio/out/ot-ctl'), license: 'BSD-3-Clause AND MIT AND Apache-2.0 AND (Apache-2.0 WITH LLVM-exception)', source: SRC },
  { name: 'ns-rcp', file: repo('frames/sonoff-nspanel-pro-120/tools/radio/out/rcp.gbl'), license: 'LicenseRef-Silabs-MSLA AND Zlib AND BSD-3-Clause', source: SRC },
  { name: 'ns-router', file: repo('frames/sonoff-nspanel-pro-120/tools/radio/out/router.gbl'), license: 'LicenseRef-Silabs-MSLA AND Zlib AND BSD-3-Clause', source: SRC },
  { name: 'ns-serial-bridge', file: repo('frames/sonoff-nspanel-pro-120/tools/serial-bridge/out/glassworks_serial_bridge-aarch64'), license: 'MIT', source: `${SRC}/tree/main/frames/sonoff-nspanel-pro-120/tools/serial-bridge (static musl aarch64, built with frames/sonoff-nspanel-pro-120/tools/serial-bridge/build.sh --arch aarch64)` },
  { name: 'ns-rro-hotspot-name', file: repo('frames/sonoff-nspanel-pro-120/tools/root/overlays/out/hotspot-name.apk'), license: 'MIT', source: `${SRC}/tree/main/frames/sonoff-nspanel-pro-120/tools/root/overlays/hotspot-name` },
  // the frame's own first boot (tools/root/test/run.sh), not the shared one: it only enables USB debugging for the key the loader already authorized
  { name: 'ns-firstboot-sh', file: repo('frames/sonoff-nspanel-pro-120/tools/root/glassworks_firstboot.sh'), license: 'MIT', source: SRC },
  { name: 'ns-bootanimation', file: repo('branding/sonoff-nspanel-pro-120/bootanimation.zip'), license: 'MIT', source: `${SRC}/tree/main/branding/sonoff-nspanel-pro-120` },
  { name: 'ns-splash', file: repo('branding/sonoff-nspanel-pro-120/bootlogo.bmp'), license: 'MIT', source: `${SRC}/tree/main/branding/sonoff-nspanel-pro-120` },
  // SONOFF NSPanel Pro (Gen 2): frame config, init services, agent, MG24 radio GBLs, 480x480 boot animation, and RSCE splash (shares xl-verify, Android 11 xl-rro-* overlays, ns-radio-sh, ns-modes-sh, ns-radio-tool, ns-otbr-agent, ns-ot-ctl, and ns-serial-bridge)
  { name: 'gen2-rc', file: repo('frames/sonoff-nspanel-pro-gen2/tools/root/glassworks.rc'), license: 'MIT', source: SRC },
  { name: 'gen2-frame-sh', file: repo('frames/sonoff-nspanel-pro-gen2/tools/root/glassworks_frame.sh'), license: 'MIT', source: SRC },
  { name: 'gen2-agent-sh', file: repo('frames/sonoff-nspanel-pro-gen2/tools/root/glassworks_agent.sh'), license: 'MIT', source: SRC },
  { name: 'gen2-ncp', file: repo('frames/sonoff-nspanel-pro-gen2/tools/radio/out/ncp.gbl'), license: 'LicenseRef-Silabs-MSLA AND Zlib AND BSD-3-Clause', source: SRC },
  { name: 'gen2-rcp', file: repo('frames/sonoff-nspanel-pro-gen2/tools/radio/out/rcp.gbl'), license: 'LicenseRef-Silabs-MSLA AND Zlib AND BSD-3-Clause', source: SRC },
  { name: 'gen2-router', file: repo('frames/sonoff-nspanel-pro-gen2/tools/radio/out/router.gbl'), license: 'LicenseRef-Silabs-MSLA AND Zlib AND BSD-3-Clause', source: SRC },
  { name: 'gen2-bootanimation', file: repo('branding/sonoff-nspanel-pro-gen2/bootanimation.zip'), license: 'MIT', source: `${SRC}/tree/main/branding/sonoff-nspanel-pro-gen2` },
  { name: 'gen2-splash', file: repo('branding/sonoff-nspanel-pro-gen2/bootlogo.bmp'), license: 'MIT', source: `${SRC}/tree/main/branding/sonoff-nspanel-pro-gen2` },
  // lululemon Studio Mirror 1.1: frame config, init services, agent, hybrid verifier, and 1080x1920 boot animation
  { name: 'mirror11-rc', file: repo('frames/lululemon-mirror-1.1/tools/root/glassworks.rc'), license: 'MIT', source: SRC },
  { name: 'mirror11-frame-sh', file: repo('frames/lululemon-mirror-1.1/tools/root/glassworks_frame.sh'), license: 'MIT', source: SRC },
  { name: 'mirror11-agent-sh', file: repo('frames/lululemon-mirror-1.1/tools/root/glassworks_agent.sh'), license: 'MIT', source: SRC },
  { name: 'mirror11-verify', file: repo('frame-agent/verify/out/glassworks_verify-pq-aarch64'), license: 'MIT AND BSD-2-Clause', source: `${SRC}/tree/main/frame-agent/verify (glassworks_verify.c --pq: Monocypher 4.0.3 + slhdsa-c + musl, frame-agent/verify/build.sh --pq --arch aarch64)` },
  { name: 'mirror11-rro-hotspot-name', file: repo('frames/lululemon-mirror-1.1/tools/root/overlays/out/hotspot-name.apk'), license: 'MIT', source: `${SRC}/tree/main/frames/lululemon-mirror-1.1/tools/root/overlays/hotspot-name` },
  { name: 'mirror11-bootanimation', file: repo('branding/lululemon-mirror-1.1/bootanimation.zip'), license: 'MIT', source: `${SRC}/tree/main/branding/lululemon-mirror-1.1` },
  // Dahua VTH5341G-W: PX30 MaskROM RAM helpers (unmodified Rockchip rkbin), frame config, init services, agent, 1024x600 boot animation, and RSCE splash (shares xl-verify)
  { name: 'px30-ddr', file: PX30_DDR, sha256: '285a87e760a3586953f637b6de0fe80745b0ecf455dfb052bc3ecfc8b756cb7e', license: 'LicenseRef-Rockchip-rkbin', source: 'https://github.com/rockchip-linux/rkbin/blob/3e288fe814e059dd06833495f845cab04ac20a5c/bin/rk33/px30_ddr_333MHz_v2.12.bin' },
  { name: 'px30-usbplug', file: PX30_USBPLUG, sha256: '3886c1552e64274c614852d4447c9f1b8def67048b7209e1bc0a5c2283e8b362', license: 'LicenseRef-Rockchip-rkbin', source: 'https://github.com/rockchip-linux/rkbin/blob/3e288fe814e059dd06833495f845cab04ac20a5c/bin/rk33/px30_usbplug_v1.42.bin' },
  { name: 'vth-rc', file: repo('frames/dahua-vth5341g/tools/root/glassworks.rc'), license: 'MIT', source: SRC },
  { name: 'vth-frame-sh', file: repo('frames/dahua-vth5341g/tools/root/glassworks_frame.sh'), license: 'MIT', source: SRC },
  { name: 'vth-agent-sh', file: repo('frames/dahua-vth5341g/tools/root/glassworks_agent.sh'), license: 'MIT', source: SRC },
  { name: 'vth-bootanimation', file: repo('branding/dahua-vth5341g/bootanimation.zip'), license: 'MIT', source: `${SRC}/tree/main/branding/dahua-vth5341g` },
  { name: 'vth-splash', file: repo('branding/dahua-vth5341g/bootlogo.bmp'), license: 'MIT', source: `${SRC}/tree/main/branding/dahua-vth5341g` },
  { name: 'vth-rro-hotspot-name', file: repo('frames/dahua-vth5341g/tools/root/overlays/prebuilt/hotspot-name.apk'), license: 'MIT', source: `${SRC}/tree/main/frames/dahua-vth5341g/tools/root/overlays/hotspot-name` },
  { name: 'vth-rro-boot-strings', file: repo('frames/dahua-vth5341g/tools/root/overlays/prebuilt/boot-strings.apk'), license: 'MIT', source: `${SRC}/tree/main/frames/dahua-vth5341g/tools/root/overlays/boot-strings` },
  { name: 'kiosk-apk', file: KIOSK, license: 'MIT', source: `${SRC}/tree/main/app` },
  ...(process.env.XL_APK || existsSync(XL_APK) ? [{ name: 'xl-apk', file: XL_APK, license: 'MIT', source: `${SRC}/tree/main/frames/shelly-wall-display-xl/android` }] : []),
  ...(process.env.X1I_APK || existsSync(X1I_APK) ? [{ name: 'x1i-apk', file: X1I_APK, license: 'MIT', source: `${SRC}/tree/main/frames/shelly-wall-display-x1i/android` }] : []),
  // eslint-disable-next-line security/detect-non-literal-fs-filename -- repo debug APK path or validated X2I_APK developer override
  ...(process.env.X2I_APK || existsSync(X2I_APK) ? [{ name: 'x2i-apk', file: X2I_APK, license: 'MIT', source: `${SRC}/tree/main/frames/shelly-wall-display-x2i/android` }] : []),
  ...(process.env.NSPANEL_APK || existsSync(NSPANEL_APK) ? [{ name: 'ns-apk', file: NSPANEL_APK, license: 'MIT', source: `${SRC}/tree/main/frames/sonoff-nspanel-pro-120/android` }] : []),
  // eslint-disable-next-line security/detect-non-literal-fs-filename -- repo debug APK path or validated GEN2_APK developer override
  ...(existsSync(GEN2_APK) ? [{ name: 'gen2-apk', file: GEN2_APK, license: 'MIT', source: `${SRC}/tree/main/frames/sonoff-nspanel-pro-gen2/android` }] : []),
  // eslint-disable-next-line security/detect-non-literal-fs-filename -- repo debug APK path or validated VTH_APK developer override
  ...(existsSync(VTH_APK) ? [{ name: 'vth-apk', file: VTH_APK, license: 'MIT', source: `${SRC}/tree/main/frames/dahua-vth5341g/android` }] : []),
  ...(process.env.MIRROR11_APK || existsSync(MIRROR11_APK) ? [{ name: 'mirror11-apk', file: MIRROR11_APK, license: 'MPL-2.0', source: `${SRC}/tree/main/frames/generic-android` }] : []),
  ...(KEYBOARD || process.argv.includes('--remote') ? [{ name: 'keyboard-apk', file: KEYBOARD ?? '', license: 'Apache-2.0', source: 'https://github.com/rkkr/simple-keyboard' }] : []),
];

// --remote (the Vercel build): the binaries come from pinned URLs (assets.lock.json) instead of this computer, and
// no release-backed app APK (installer.json `apk.asset`) is staged: Kiln's wizard takes it from the newest release of
// the frame's line when someone installs (kiln/apps/kiln/src/wizard/assets.ts), through Refract, so a release reaches
// Kiln with no deploy. Locally a frame's debug build is staged, and the page installs that instead.
const REMOTE = process.argv.includes('--remote');
const DYNAMIC_APKS = new Set(
  readdirSync(join(REPO, 'frames'), { withFileTypes: true })
    .filter((d) => d.isDirectory())
    .map((d) => join(REPO, 'frames', d.name, 'design/installer.json'))
    .filter((p) => existsSync(p))
    .map((p) => JSON.parse(readFileSync(p, 'utf8')).apk?.asset)
    .filter((name) => typeof name === 'string' && name.length > 0),
);
const sha = (b) => createHash('sha256').update(b).digest('hex');

async function download(url) {
  const r = await fetch(url, { redirect: 'follow', headers: { 'user-agent': 's1-unleashed-installer-build' } });
  if (!r.ok) throw new Error(`${url}: HTTP ${r.status}`);
  return Buffer.from(await r.arrayBuffer());
}

rmSync(join(OUT, 'blobs'), { recursive: true, force: true });
mkdirSync(join(OUT, 'blobs'), { recursive: true });
const manifest = [];
let missing = 0;
const lock = REMOTE ? JSON.parse(readFileSync(join(WEB, 'assets.lock.json'), 'utf8')).assets : [];
for (const a of assets) {
  const pinned = lock.find((l) => l.name === a.name);
  if (REMOTE && DYNAMIC_APKS.has(a.name)) continue;
  let data;
  if (pinned) {
    data = await download(pinned.url);
    if (sha(data) !== pinned.sha256) { console.error(`BAD SHA-256 ${a.name}: ${pinned.url} is ${sha(data)}, expected ${pinned.sha256}`); process.exit(1); }
    a.license = pinned.license; a.source = pinned.source; a.file = pinned.url;
  } else {
    if (!existsSync(a.file)) {
      if (REMOTE && (a.name === 'keyboard-apk' || a.remoteOptional)) continue;
      console.error(`MISSING ${a.name}: ${a.file}`); missing++; continue;
    }
    data = readFileSync(a.file);
    if (a.sha256 && a.sha256 !== sha(data)) { console.error(`BAD SHA-256 ${a.name}: ${a.file} is ${sha(data)}, expected ${a.sha256}`); process.exit(1); }
  }
  const sha256 = sha(data);
  const path = `blobs/${a.name}`;
  writeFileSync(join(OUT, path), data);
  manifest.push({ name: a.name, path, sha256, size: data.length, license: a.license, source: a.source });
  console.log(`${a.name.padEnd(14)} ${String(data.length).padStart(10)}  ${sha256.slice(0, 16)}  ${a.file}`);
}
if (missing) { console.error(`${missing} asset(s) missing: not writing the manifest`); process.exit(1); }
writeFileSync(join(OUT, 'manifest.json'), JSON.stringify({ generated: new Date().toISOString(), assets: manifest }, null, 2) + '\n');
console.log(`wrote ${join(OUT, 'manifest.json')} (${manifest.length} assets)`);
