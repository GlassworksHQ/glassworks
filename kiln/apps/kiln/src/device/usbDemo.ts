// Development and preview only (<route>?demo=…): a UsbFrame's simulated device (its UsbSim) behind the real recipe, so
// each screen can be seen and captured without one. `run` waits for clicks like the real page; the other names go to
// one screen.
import type { UsbFrame, UsbInstalled, UsbSim } from '@glassworks/kiln-core';
import { fakeReleaseRoute, type FakeRelease } from '../release/demo';
import { standardDemo } from '../standard/demo';
import type { StandardSession } from '../standard/session';
import { withAppStreams } from '../wizard/demo';
import { UsbSession, type Device } from './usbSession';

export const USB_DEMOS = [
  'run', 'find', 'find-release', 'find-release-beta', 'find-release-none', 'find-release-bad', 'undo-find', 'undo-admin', 'undo-admin-kept', 'named', 'brand', 'debug', 'debug-generic', 'allow', 'installing', 'installing-slow', 'vendor', 'setup', 'setup-wifi', 'setup-ha', 'setup-panes', 'done', 'done-untested', 'done-old', 'done-refused', 'done-lock', 'done-32bit', 'done-legacy', 'error-legacy', 'undo-done', 'undo-done-left', 'undo-done-play', 'undo-done-mixed', 'undo-done-empty', 'error', 'own-frame',
] as const;
export type UsbDemo = (typeof USB_DEMOS)[number];

/**
 * `fast`: no delays (the tests). `handOver`: the page's, which gives the installed device to the standard flow (setup is
 * its App step, setup-wifi Wi-Fi, setup-ha Home Assistant, setup-panes Panes, done… its Done).
 */
export async function usbDemo(frame: UsbFrame, sim: UsbSim, name: UsbDemo, fast = false, handOver?: (p: Device, installed: UsbInstalled) => StandardSession | undefined): Promise<UsbSession> {
  // installing-slow: the same stop, with the note that Kiln still waits (after three minutes on a real one)
  const slow = name === 'installing-slow';
  const d = sim.demo(slow ? 'installing' : name, { fast });
  // the app answers set-up over its setup channel and Improv once it is on (setup-wifi: not on Wi-Fi yet)
  // (only with a page to hand over to: without, the install hands over to the device's own setup page, as the fake answers)
  const device: Device = handOver
    ? Object.assign(withAppStreams(d.device, { online: name !== 'setup-wifi', radio: false, ...(name === 'setup-panes' && sim.panes ? { panes: { cards: sim.panes } } : {}) }), { app: d.device.app })
    : d.device;
  // find-release…: the APK from a stand-in release of the frame's line (?apk=release); the first screen downloads it.
  // done-32bit: the release on a device whose ABI isn't the line's default, through to Done (issue 700).
  // done-legacy: on an Android that takes the build for older ones. error-legacy: that line has no release
  const kind = ({ 'find-release': 'out', 'find-release-beta': 'beta', 'find-release-none': 'none', 'find-release-bad': 'bad', 'done-32bit': 'out', 'done-legacy': 'out', 'error-legacy': 'out' } as Partial<Record<UsbDemo, FakeRelease>>)[name];
  const route = (k: FakeRelease): typeof fetch => {
    const tick = (ms: number) => new Promise<void>((r) => setTimeout(r, fast ? 0 : ms));
    const main = fakeReleaseRoute(k, d.release ?? d.apk, tick, frame.apk.line);
    const line = frame.apk.older?.line;
    if (!line || !d.older) return main;
    const older = fakeReleaseRoute(name === 'error-legacy' ? 'none' : k, d.older, tick, line);
    return ((u, init) => (String(u).includes(`/${line}`) ? older : main)(u, init)) as typeof fetch;
  };
  let standard: StandardSession | undefined;
  const s = new UsbSession({
    frame,
    findUsb: async () => d.usb,
    connect: () => (name === 'allow' ? new Promise(() => {}) : Promise.resolve(device)),
    // undo-admin: straight to the person's turn, which stays; undo-admin-kept: straight past it, to the stop
    sleep: (ms) => new Promise((r) => setTimeout(r, name === 'undo-admin' ? (s.state.hand ? 400 : 0) : fast || name === 'undo-admin-kept' ? 0 : Math.min(ms, 400))),
    homeTimeoutMs: 10 * 60_000,
    setupTries: 2,
    ...(slow ? { slowMs: 1000 } : {}),
    ...(handOver ? { handOver: (p: Device, i: UsbInstalled) => { standard = handOver(p, i); } } : {}),
    ...(kind ? { release: route(kind) } : {}),
  }, true);
  if (kind && name.startsWith('find-')) return s;
  if (kind) await s.loadRelease();
  else await s.pickApk(d.apkName, d.apk);
  if (name === 'run' || name === 'find') return s;
  if (name.startsWith('undo-')) s.setFlow('undo');
  if (name === 'undo-find') return s;
  await s.find();
  if (name === 'named' || name === 'brand') return s;
  if (!d.known) { s.pickBrand('other'); s.chooseBrand(); } else s.toSteps();
  if (name === 'debug' || name === 'debug-generic') return s;
  const done = s.connect();
  if (name === 'allow' || name === 'undo-admin' || name === 'installing' || slow || name === 'vendor') return s;
  await done;
  if (!standard) return s; // an undo, an error, or no page to hand over to (the tests)
  await standardDemo(standard, name === 'setup' ? 'app' : name === 'setup-wifi' ? 'wifi' : name === 'setup-ha' ? 'home-assistant' : name === 'setup-panes' ? 'panes' : 'done');
  return s;
}
