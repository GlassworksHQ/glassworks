// @vitest-environment jsdom
// Glassworks on the Mirror's stock software (the in-place recipe), on the engine's image session with the Mirror's
// declaration and its simulated stock Mirror (its sim's `inPlace`): the stage, the bundle over the local network or
// Bluetooth (or this browser's copy), Kiln's refusals before any system write, the restore point kept and read back
// with its download, the writes, the app over adb, and the way back. Every serial and address is made up.
import { Blob as NodeBlob } from 'node:buffer';
import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import type { ReactNode } from 'react';
import { afterEach, beforeAll, describe, expect, it, vi } from 'vitest';

vi.mock('next/link', () => ({ default: ({ href, children, ...p }: { href: string; children: ReactNode }) => <a href={href} {...p}>{children}</a> }));

import { BackupIntegrityError, readNamedBackupZip, recordRestoreFiles, sha256Hex, type InPlaceCode, type InPlaceSimDevice } from '@glassworks/kiln-core';
import { FAKE_SERIAL, buildFakeGwsbBundle } from '@glassworks/lululemon-mirror-installer/fakes';
import { kilnSim } from '@glassworks/lululemon-mirror-installer/sim';
import type { PanelShell } from '@glassworks/adb';
import { AppSession } from '../src/device/appSession';
import type { BluetoothLike } from '../src/device/channels';
import { ImageFlow, inPlaceStep, installRoutes } from '../src/device/DevicePage';
import { imageRail } from '../src/device/ImageScreens';
import { imageDemo } from '../src/device/imageDemo';
import { ImageSession, sessionSeen, type DeviceProgress, type ImageDeps, type ProgressMark, type Seen } from '../src/device/imageSession';
import { installFakeIdb } from '../../../packages/kiln-core/test/fakeIdb';
import { idbInPlaceStore, memoryInPlaceStore, restorePointZip, type InPlaceStore } from '../src/device/inPlace';
import { routesOf } from '../src/app/[frame]/frames';
import { withAppStreams } from '../src/wizard/demo';
import { latestRestore } from './latest-restore';
import { handTo, mirrorEntry, mirrorFrame } from './mirror-frame';

beforeAll(() => {
  // a browser that has WebUSB over HTTPS: without it every flow stops on the Browser screen (issue 849)
  Object.defineProperty(navigator, 'usb', { configurable: true, value: {} });
  Object.defineProperty(window, 'isSecureContext', { configurable: true, value: true });
  // the restore point's download: a link the page clicks, which jsdom can't follow
  URL.createObjectURL = () => 'blob:kiln-test';
  URL.revokeObjectURL = () => {};
  HTMLAnchorElement.prototype.click = function click() {};
  window.matchMedia = ((q: string) => ({ matches: q.includes('reduce'), media: q, addEventListener() {}, removeEventListener() {} })) as never;
  globalThis.ResizeObserver = class { observe() {} disconnect() {} } as never;
  vi.spyOn(console, 'error').mockImplementation(() => {});
});
/** Every session a test made: an Undo it leaves open would still count when a later test closes the page. */
const opened: ImageSession[] = [];
afterEach(() => { for (const image of opened.splice(0)) image.undoStats.leave(); cleanup(); });

const sim = kilnSim.inPlace!;
const RECIPE = mirrorFrame.imageFlow.recipes.find((r) => r.mode === 'in-place')!;
const frame = { ...mirrorFrame, imageFlow: { ...mirrorFrame.imageFlow, inPlace: sim.code } };

function tab(): DeviceProgress & { mark?: ProgressMark } {
  const t: DeviceProgress & { mark?: ProgressMark } = { get: () => t.mark, set: (m) => { t.mark = m; } };
  return t;
}

interface Rig { image: ImageSession; dev: InPlaceSimDevice; store: InPlaceStore; progress: ReturnType<typeof tab>; flashed: string[]; adb: () => PanelShell;
  /** how many fastboot connections Kiln let go of (FastbootLike `close`) */
  closes: () => number }

/** A session on a simulated stock Mirror; `store` and `progress` carry over to a second browser load or a second run. */
function rig(o: { lan?: 'ok' | 'drop-midway' | 'offline' | 'lna-denied'; tampered?: boolean; refusedBuild?: boolean; systemNotTaken?: boolean; unreadable?: boolean; store?: InPlaceStore; progress?: ReturnType<typeof tab>; seen?: Seen;
  dev?: InPlaceSimDevice; deps?: Partial<ImageDeps>; code?: Partial<InPlaceCode>;
  /** the frame's limit on one adb read (its `timings.readMs`) */
  readMs?: number;
  /** adb commands the device never answers (it stops answering partway, say) */
  hangs?: (cmd: string) => boolean;
  /** a write (`flash <partition>`) or a restart (`reboot`) that fails, by what it is and how many such calls came before it */
  fail?: (what: string, n: number) => boolean } = {}): Rig {
  const dev = o.dev ?? sim.device({ lan: o.lan ?? 'ok', tampered: o.tampered, refusedBuild: o.refusedBuild, systemNotTaken: o.systemNotTaken, unreadable: o.unreadable });
  const store = o.store ?? memoryInPlaceStore();
  const progress = o.progress ?? tab();
  const flashed: string[] = [];
  const calls = new Map<string, number>();
  let closes = 0;
  const failing = (what: string) => { const n = calls.get(what) ?? 0; calls.set(what, n + 1); if (o.fail?.(what, n)) throw new Error(`the bootloader stopped answering (${what})`); };
  const fastboot = () => {
    const fb = dev.fastboot();
    return { ...fb,
      flashBlob: async (p: string, b: Blob, on?: (x: number) => void) => { failing(`flash ${p}`); await fb.flashBlob(p, b, on); flashed.push(p); },
      reboot: async () => { failing('reboot'); await fb.reboot(); },
      close: async () => { closes++; } };
  };
  const withCode = o.code ? { ...frame, imageFlow: { ...frame.imageFlow, inPlace: { ...sim.code, ...o.code } } } : frame;
  const frame_ = o.readMs ? { ...withCode, timings: { ...withCode.timings, readMs: o.readMs } } : withCode;
  const adb = () => {
    const a = dev.adb();
    const hung: PanelShell = o.hangs ? { ...a, run: (cmd, signal) => (o.hangs!(cmd) ? new Promise(() => {}) : a.run(cmd, signal)) } : a;
    return Object.assign(withAppStreams(hung, { online: true, radio: false }), { rebootToBootloader: () => a.rebootToBootloader!() });
  };
  const app = new AppSession({ frame, connect: async () => { throw new Error('not here'); } }, true);
  const apk = mirrorEntry.sim.apk();
  const image = new ImageSession({
    frame: frame_,
    images: { fetch: async () => {}, download: async () => {}, file: async () => new Blob([]), check: async () => {}, build: async () => { throw new Error('no'); },
      wifi: async () => new Blob([]), adbKey: async () => new Blob([]), systemKey: async () => new Blob([]), discard: async () => {} },
    requestFastboot: async () => fastboot(),
    requestAdb: async () => adb(),
    adbKey: () => 'QAAA= kiln@test',
    apk: () => apk,
    sleep: async () => {},
    simulated: true,
    progress,
    ...(o.seen ? { seen: o.seen } : {}),
    inPlaceStore: store,
    bluetooth: dev.bluetooth as BluetoothLike,
    agentFetch: dev.fetch,
    localNetworkPermission: async () => (o.lan === 'lna-denied' ? 'denied' : 'granted'),
    bleStallMs: 2000,
    handOver: handTo().handOver,
    ...o.deps,
  });
  opened.push(image);
  void app;
  return { image, dev, store, progress, flashed, adb, closes: () => closes };
}

/** Choose the in-place install, the first fastboot session, the warning, and the stage written and restarted. */
async function toReceive(r: Rig) {
  const { image } = r;
  image.pick(RECIPE.id);
  image.choose();
  expect(image.state.screen).toBe('image');
  image.toFastboot();
  expect(image.state).toMatchObject({ screen: 'fastboot', round: 1 });
  await image.connectFastboot();
  expect(image.state.screen).toBe('confirm');
  image.understand(true);
  await image.flash();
  expect(image.state).toMatchObject({ screen: 'receive', round: 1 });
}

/**
 * Receive (over the Mirror's own Wi-Fi, or Bluetooth), the second fastboot session, and the restore point saved and
 * checked. `copy`: the person downloads its copy too, which Continue waits for.
 */
async function toRestorePoint(r: Rig, via: 'wifi' | 'ble' = 'wifi', copy = true) {
  if (via === 'wifi') await r.image.receiveWifi();
  else await r.image.receive();
  expect(r.image.state).toMatchObject({ screen: 'fastboot', round: 2 });
  await r.image.connectFastboot();
  await readyRestorePoint(r);
  if (copy) await saveCopy(r.image);
}

/** The person downloads the restore point's copy and says it's saved: Continue opens. */
async function saveCopy(image: ImageSession) {
  const zip = await image.restoreZip();
  await image.confirmCopy();
  return zip;
}

/** Waits for the restore point to be saved and checked. */
async function readyRestorePoint(r: Rig) {
  for (let i = 0; i < 200 && r.image.state.restorePoint?.status !== 'ready'; i++) await new Promise((x) => setTimeout(x, 5));
  expect(r.image.state.screen).toBe('restore-point');
  expect(r.image.state.restorePoint?.status).toBe('ready');
}

describe('Glassworks on the stock software', () => {
  it('stages, receives over the local network, keeps a restore point, writes, installs the app, and hands over', async () => {
    const r = rig();
    await toReceive(r);
    expect(r.flashed).toEqual(['userdata']); // the stage: userdata only, system untouched
    expect(r.progress.mark).toMatchObject({ at: 'staged', serial: FAKE_SERIAL });
    await toRestorePoint(r);
    expect(r.image.state.receive?.channel).toBe('lan');
    expect(r.progress.mark).toMatchObject({ at: 'received', serial: FAKE_SERIAL });
    expect(r.progress.mark?.secret).toBeUndefined(); // the secret goes once the bundle is in
    expect(r.flashed).toEqual(['userdata']); // nothing written to system before the restore point is saved
    await r.image.continueInstall();
    expect(r.flashed).toEqual(['userdata', 'system', 'userdata']);
    expect(r.image.state.screen).toBe('adb');
    await r.image.connectAdb();
    expect(r.image.state.firstBoot).toMatchObject({ home: { result: 'set' }, updates: { state: 'on' } });
    expect(r.progress.mark).toBeUndefined();
    const log = r.image.state.log.join('\n');
    expect(log).not.toContain(FAKE_SERIAL);
    expect(log).toContain('Device Owner: set');
    // the bootloader can't read the system write back: Kiln reads services.jar back over adb before the app goes on
    expect(log).toContain('services.jar on the Mirror matches what Kiln wrote');
    expect(log.indexOf('matches what Kiln wrote')).toBeLessThan(log.indexOf('Installing'));
  });

  it('on a reinstall over Glassworks (stock\'s hotspot turned off), gives the helper the person\'s network and reaches it there', async () => {
    // the frame's check runs over adb before the restart (the Mirror's: Glassworks is installed, inplace.test.ts)
    let asked: PanelShell | undefined;
    // what Kiln hands the frame's stage (the sim's stand-in ignores the network; inplace.test.ts checks the real one
    // writes it as Android's Wi-Fi reads it)
    let staged: Parameters<InPlaceCode['stage']>[0] | undefined;
    const r = rig({ code: { ownWifiGone: async (p) => { asked = p; return true; }, stage: async (o) => { staged = o; return sim.code.stage(o); } } });
    r.image.setWifi({ ssid: 'HomeNet', password: 'correcthorse' });
    r.image.pick(RECIPE.id);
    r.image.choose();
    r.image.toFastboot();
    await r.image.restartToFastboot();
    expect(r.image.state.restarted).toBe(true);
    expect(asked).toBeTruthy();
    await r.image.connectFastboot();
    r.image.understand(true);
    await r.image.flash();
    expect(r.image.state).toMatchObject({ screen: 'receive', round: 1 });
    const log = r.image.state.log.join('\n');
    expect(log).toContain('own Wi-Fi network is off since its earlier install');
    expect(log).toContain('the setup agent, this browser\'s adb key, its signing secret and your network, on a fresh userdata');
    expect(log).not.toContain('HomeNet'); // the person's network stays out of the log
    expect(staged?.wifi).toEqual({ ssid: 'HomeNet', password: 'correcthorse' });
    // no "join mirror-<serial>" screen: the Bluetooth way, with the local network the agent joined
    expect(r.image.state.receive).toMatchObject({ network: null });
    expect(r.progress.mark).toMatchObject({ at: 'staged', noOwnWifi: true });
    await toRestorePoint(r, 'ble');
    expect(r.image.state.receive?.channel).toBe('lan');
  });

  it('without its own Wi-Fi, the download by hand starts at the Mirror\'s address from before the restart, until Bluetooth says (#944)', async () => {
    const r = rig({ code: { ownWifiGone: async () => true, lanAddress: async () => '192.0.2.44' } });
    r.image.setWifi({ ssid: 'HomeNet', password: 'correcthorse' });
    r.image.pick(RECIPE.id);
    r.image.choose();
    r.image.toFastboot();
    await r.image.restartToFastboot();
    await r.image.connectFastboot();
    r.image.understand(true);
    await r.image.flash();
    expect(r.image.state.receive).toMatchObject({ network: null, pageUrl: 'http://192.0.2.44:18765/', pageGuessed: true });
    expect(r.progress.mark).toMatchObject({ at: 'staged', noOwnWifi: true, lanHost: '192.0.2.44' });
    // what the agent says over Bluetooth replaces the guess
    await toRestorePoint(r, 'ble');
    expect(r.image.state.receive?.pageGuessed).toBeUndefined();
  });

  it('a reload on receive keeps the guessed address, but never one that isn\'t an address', async () => {
    const kept = tab();
    kept.set({ at: 'staged', image: RECIPE.id, secret: '00'.repeat(32), serial: FAKE_SERIAL, noOwnWifi: true, lanHost: '192.0.2.44' });
    expect(rig({ progress: kept }).image.state.receive).toMatchObject({ pageUrl: 'http://192.0.2.44:18765/', pageGuessed: true });
    const changed = tab();
    changed.set({ at: 'staged', image: RECIPE.id, secret: '00'.repeat(32), serial: FAKE_SERIAL, noOwnWifi: true, lanHost: 'evil.example/x#' });
    expect(rig({ progress: changed }).image.state.receive).toMatchObject({ pageUrl: null });
    expect(rig({ progress: changed }).image.state.receive?.pageGuessed).toBeUndefined();
  });

  it('a Mirror that stops answering the Wi-Fi check still restarts, within the read limit, and keeps the network out of the stage', async () => {
    // the Mirror's own check (pm list packages) on a shell that never answers it
    const r = rig({ code: { ownWifiGone: sim.code.ownWifiGone }, readMs: 50, hangs: (c) => c.startsWith('pm list packages') });
    r.image.setWifi({ ssid: 'HomeNet', password: 'correcthorse' });
    r.image.pick(RECIPE.id);
    r.image.choose();
    r.image.toFastboot();
    const t0 = Date.now();
    await r.image.restartToFastboot();
    expect(Date.now() - t0).toBeLessThan(5_000);
    expect(r.image.state).toMatchObject({ restarted: true, connecting: false });
    expect(r.image.state.connectError).toBeUndefined();
    await r.image.connectFastboot();
    r.image.understand(true);
    await r.image.flash();
    // unknown counts as no: the Mirror's own Wi-Fi, as before the check
    expect(r.image.state.receive).toMatchObject({ network: `mirror-${FAKE_SERIAL}` });
    expect(r.image.state.log.join('\n')).toContain('the setup agent, this browser\'s adb key and its signing secret, on a fresh userdata');
    expect(r.progress.mark?.noOwnWifi).toBeUndefined();
  });

  it('keeps the stage free of the person\'s network when the Mirror\'s own Wi-Fi is still there', async () => {
    let staged: Parameters<InPlaceCode['stage']>[0] | undefined;
    const r = rig({ code: { ownWifiGone: async () => false, stage: async (o) => { staged = o; return sim.code.stage(o); } } });
    r.image.setWifi({ ssid: 'HomeNet', password: 'correcthorse' });
    r.image.pick(RECIPE.id);
    r.image.choose();
    r.image.toFastboot();
    await r.image.restartToFastboot();
    await r.image.connectFastboot();
    r.image.understand(true);
    await r.image.flash();
    expect(r.image.state.receive).toMatchObject({ network: `mirror-${FAKE_SERIAL}` });
    expect(r.image.state.log.join('\n')).toContain('the setup agent, this browser\'s adb key and its signing secret, on a fresh userdata');
    expect(r.progress.mark?.noOwnWifi).toBeUndefined();
    expect(staged).toBeTruthy();
    expect(staged?.wifi).toBeUndefined(); // the agent would switch Wi-Fi to client and close stock's hotspot
  });

  it('a reload on receive keeps knowing the Mirror\'s own Wi-Fi is gone', async () => {
    const progress = tab();
    progress.set({ at: 'staged', image: RECIPE.id, secret: '00'.repeat(32), serial: FAKE_SERIAL, noOwnWifi: true });
    const r = rig({ progress });
    expect(r.image.state).toMatchObject({ screen: 'receive', resumed: 'staged' });
    expect(r.image.state.receive).toMatchObject({ network: null });
  });

  it('asks the person to join the Mirror\'s own Wi-Fi, sees when this computer has, and keeps their Wi-Fi out of the stage', async () => {
    const r = rig({ deps: { hotspotPollMs: 5 } });
    r.image.setWifi({ ssid: 'HomeNet', password: 'correcthorse' });
    await toReceive(r);
    expect(r.image.state.receive).toMatchObject({ network: `mirror-${FAKE_SERIAL}` });
    for (let i = 0; i < 100 && !r.image.state.receive?.joined; i++) await new Promise((x) => setTimeout(x, 5));
    expect(r.image.state.receive).toMatchObject({ stage: 'ready', joined: true });
    expect(r.image.state.log.join('\n')).toContain('the setup agent, this browser\'s adb key and its signing secret, on a fresh userdata');
    await toRestorePoint(r);
    expect(r.image.state.leftHotspot).toBe(true);
  });

  it('a Wi-Fi transfer that drops offers Bluetooth: Kiln doesn\'t switch on its own, and Bluetooth then goes over Bluetooth alone', async () => {
    const r = rig({ lan: 'drop-midway' });
    await toReceive(r);
    await r.image.receiveWifi();
    expect(r.image.state.receive).toMatchObject({ stage: 'wifi-unreachable', wifiFailed: 'unreachable' });
    expect(r.image.state.screen).toBe('receive');
    await toRestorePoint(r, 'ble');
    expect(r.image.state.receive?.channel).toBe('ble');
    expect(r.image.state.receive?.fallback).toBeNull();
  });

  it('a second run takes the bundle this browser kept only while the frame says it still fits the device', async () => {
    const store = memoryInPlaceStore();
    const first = rig({ store });
    await toReceive(first);
    await toRestorePoint(first);
    const second = rig({ store, code: { keptMatches: () => true } });
    await toReceive(second);
    await toRestorePoint(second, 'ble');
    expect(second.image.state.receive?.channel).toBe('cache');
    expect(second.image.state.log.join('\n')).toContain('this browser\'s saved copy');
  });

  it('a second run on the same Mirror takes the bundle again: its Bluetooth description can\'t say where services.jar sits now', async () => {
    const store = memoryInPlaceStore();
    const first = rig({ store });
    await toReceive(first);
    await toRestorePoint(first);
    const second = rig({ store });
    await toReceive(second);
    await toRestorePoint(second);
    expect(second.image.state.receive?.channel).toBe('lan');
  });

  it('a new run forgets what the last run\'s agent said: a file from this run\'s agent, with another jar, is taken', async () => {
    const secret = new Uint8Array(32).fill(7);
    const r = rig({ deps: { secret: () => secret } });
    await toReceive(r);
    await toRestorePoint(r); // the agent's description (its digest) read over Bluetooth
    r.image.toFastboot();
    await r.image.connectFastboot();
    r.image.understand(true);
    await r.image.flash();
    expect(r.image.state).toMatchObject({ screen: 'receive', round: 1 });
    const other = await buildFakeGwsbBundle({ secret, jarBytes: new Uint8Array(16384).fill(3) });
    await r.image.receiveFile(new NodeBlob([other.bytes as Uint8Array<ArrayBuffer>]) as unknown as Blob);
    expect(r.image.state.receive?.error ?? null).toBeNull();
    expect(r.image.state).toMatchObject({ screen: 'fastboot', round: 2 });
  });

  it('a Cancel while the bundle comes in stops it there: nothing it brings moves the install on', async () => {
    const r = rig();
    await toReceive(r);
    const p = r.image.receive();
    await r.image.cancelReceive();
    await p;
    expect(r.image.state.screen).toBe('receive');
    expect(r.image.state.receive?.stage).toBe('ready');
    expect(r.progress.mark).toMatchObject({ at: 'staged' });
  });

  it('asks before going on with a bundle whose signature doesn\'t match: nothing kept or written until the person says so', async () => {
    const r = rig({ tampered: true });
    await toReceive(r);
    await r.image.receive();
    expect(r.image.state.screen).toBe('receive');
    expect(r.image.state.receive).toMatchObject({ stage: 'unverified' });
    expect(r.flashed).toEqual(['userdata']);
    expect(await latestRestore(r.store)).toBeUndefined();
    // Back: the warning goes, and nothing moved on
    r.image.receiveAgain();
    expect(r.image.state.receive?.stage).toBe('ready');
    await r.image.receiveUnverified(); // nothing waits on a decision any more
    expect(r.image.state.screen).toBe('receive');
    expect(r.flashed).toEqual(['userdata']);
  });

  it('Continue anyway takes the bundle with every other check, and the log says the signature wasn\'t checked', async () => {
    const r = rig({ tampered: true });
    await toReceive(r);
    await r.image.receive();
    expect(r.image.state.receive?.stage).toBe('unverified');
    await r.image.receiveUnverified();
    expect(r.image.state).toMatchObject({ screen: 'fastboot', round: 2 });
    const log = r.image.state.log.join('\n');
    expect(log).toContain('went on without the signature');
    expect(log).not.toContain('and its signature');
  });

  it('a wrong serial still stops it: only a signature can be waved through', async () => {
    const r = rig();
    await toReceive(r);
    const other = await buildFakeGwsbBundle({ secret: new Uint8Array(32).fill(9), serialno: 'OTHERSERIAL' });
    await r.image.receiveFile(new NodeBlob([other.bytes as Uint8Array<ArrayBuffer>]) as unknown as Blob);
    expect(r.image.state.receive).toMatchObject({ stage: 'error', channel: 'file' });
    expect(r.image.state.receive?.error).toMatch(/another device/);
    expect(r.flashed).toEqual(['userdata']);
  });

  it('stops on an odexed build before any system write', async () => {
    const r = rig({ refusedBuild: true }); // an odexed build
    await toReceive(r);
    await r.image.receive();
    expect(r.image.state.receive?.stage).toBe('error');
    expect(r.image.state.receive?.error).toMatch(/services.odex/);
    expect(r.flashed).toEqual(['userdata']);
  });

  it('a bundle file from the agent\'s page is checked like one that came over a channel', async () => {
    const r = rig();
    await toReceive(r);
    // a bundle signed with another run's secret, as from an old download
    const old = await buildFakeGwsbBundle({ secret: new Uint8Array(32).fill(9) });
    await r.image.receiveFile(new NodeBlob([old.bytes as Uint8Array<ArrayBuffer>]) as unknown as Blob);
    expect(r.image.state.receive).toMatchObject({ stage: 'unverified', channel: 'file' });
    expect(r.flashed).toEqual(['userdata']);
  });

  it('keeps Continue shut when the restore point doesn\'t read back as saved', async () => {
    const store = memoryInPlaceStore();
    const bad: InPlaceStore = { ...store, getRestore: async (s, d) => (await store.getRestore(s, d))?.map((f) => ({ ...f, data: f.data.map((x) => x ^ 1) })) };
    const r = rig({ store: bad });
    await toReceive(r);
    await r.image.receive();
    await r.image.connectFastboot();
    for (let i = 0; i < 200 && r.image.state.restorePoint?.status !== 'error' && r.image.state.restorePoint?.status !== 'ready'; i++) await new Promise((x) => setTimeout(x, 5));
    expect(r.image.state.restorePoint?.status).toBe('error');
    await r.image.continueInstall();
    expect(r.flashed).toEqual(['userdata']);
  });

  it('Continue waits for a copy of the restore point on the computer before anything is written to the system', async () => {
    const r = rig();
    await toReceive(r);
    await toRestorePoint(r, 'wifi', false);
    expect(r.image.state.restorePoint?.downloaded).toBe(false);
    await r.image.continueInstall();
    expect(r.image.state.screen).toBe('restore-point');
    expect(r.flashed).toEqual(['userdata']); // the stage alone
    await r.image.restoreZip();
    // offered, not counted: a browser can't say the download landed, so the person confirms it
    expect(r.image.state.restorePoint).toMatchObject({ offered: true, downloaded: false });
    expect(await r.store.copied(FAKE_SERIAL, r.progress.mark!.digest as string, r.image.state.restorePoint!.digest!)).toBe(false);
    await r.image.continueInstall();
    expect(r.flashed).toEqual(['userdata']);
    await r.image.confirmCopy();
    expect(r.image.state.restorePoint?.downloaded).toBe(true);
    expect(await r.store.copied(FAKE_SERIAL, r.progress.mark!.digest as string, r.image.state.restorePoint!.digest!)).toBe(true);
    await r.image.continueInstall();
    expect(r.flashed).toEqual(['userdata', 'system', 'userdata']);
  });

  it('offers the restore point as a zip the CLI\'s undo reads: the restore image, its manifest, SHA256SUMS', async () => {
    const r = rig();
    await toReceive(r);
    await toRestorePoint(r);
    const { blob, name } = await r.image.restoreZip();
    expect(name).toMatch(/^glassworks-in-place-\d{8}-\d{6}\.zip$/);
    expect(r.image.state.restorePoint).toMatchObject({ offered: true, downloaded: true }); // toRestorePoint confirmed the first copy
    const { files } = await readNamedBackupZip(new NodeBlob([await bytesOf(blob) as Uint8Array<ArrayBuffer>]) as unknown as Blob);
    expect(files.map((f) => f.filename).sort()).toEqual(['bootanimation.zip.orig', 'manifest.json', 'restore-services.sparse', 'services.jar.orig']);
    const manifest = JSON.parse(new TextDecoder().decode(files.find((f) => f.filename === 'manifest.json')!.data)) as { servicesJar: { restoreSparse: string }; kiln: { files: Record<string, { size: number; sha256: string }> } };
    expect(manifest.servicesJar.restoreSparse).toBe('restore-services.sparse');
    // each file's size and SHA-256 as made, for the way back's check before it writes
    for (const f of files.filter((x) => x.filename !== 'manifest.json')) expect(manifest.kiln.files[f.filename]).toEqual({ size: f.data.length, sha256: await sha256Hex(f.data) });
    expect(await sha256Hex(files.find((f) => f.filename === 'restore-services.sparse')!.data)).toBe(r.image.state.restorePoint?.digest);
  });
});

describe('Start over', () => {
  it('on receive: asks first, then forgets the run (its mark too) and opens the first screen, where a new run starts clean', async () => {
    const r = rig();
    await toReceive(r);
    expect(r.image.canStartOver()).toBe(true);
    r.image.startOver(); // not asked yet: nothing happens
    r.image.askStartOver();
    expect(r.image.state.startingOver).toBe(true);
    r.image.startOver();
    expect(r.image.state).toMatchObject({ screen: 'image', changed: true, startingOver: false });
    expect(r.image.state.round).toBeUndefined();
    expect(r.progress.mark).toBeUndefined();
    // a reload now opens the first screen, not receive
    expect(rig({ dev: r.dev, store: r.store, progress: r.progress }).image.state.screen).not.toBe('receive');
    // and a new run goes through its stage again
    await toReceive(r);
  });

  it('on the second fastboot and the restore point, before any system write', async () => {
    const r = rig();
    await toReceive(r);
    await r.image.receiveWifi();
    expect(r.image.state).toMatchObject({ screen: 'fastboot', round: 2 });
    expect(r.image.canStartOver()).toBe(true);
    await r.image.connectFastboot();
    for (let i = 0; i < 200 && r.image.state.restorePoint?.status !== 'ready'; i++) await new Promise((x) => setTimeout(x, 5));
    expect(r.image.state.screen).toBe('restore-point');
    expect(r.image.canStartOver()).toBe(true);
    r.image.askStartOver();
    r.image.startOver();
    expect(r.image.state.screen).toBe('image');
    expect(r.flashed).toEqual(['userdata']); // the stage alone: the system was never written
  });

  it('a restore point still saving for the run before changes nothing in the new run, and Continue waits for the new one', async () => {
    const inner = memoryInPlaceStore();
    const gates: (() => void)[] = [];
    const store: InPlaceStore = { ...inner, putRestore: async (...a: Parameters<InPlaceStore['putRestore']>) => { await new Promise<void>((x) => gates.push(x)); return inner.putRestore(...a); } };
    const r = rig({ store });
    await toReceive(r);
    await r.image.receiveWifi();
    await r.image.connectFastboot();
    await vi.waitFor(() => expect(gates).toHaveLength(1)); // the first run's save, held
    expect(r.image.state.restorePoint?.status).toBe('saving');
    r.image.askStartOver();
    r.image.startOver();
    await toReceive(r);
    await r.image.receiveWifi();
    // the stand-in agent signs with the first run's secret (it reads it off its first stage only): taken unverified
    if (r.image.state.screen === 'receive') await r.image.receiveUnverified();
    await r.image.connectFastboot();
    await vi.waitFor(() => expect(gates).toHaveLength(2)); // the new run's save, held too
    gates[0]!(); // the old save finishes now
    for (let i = 0; i < 20; i++) await new Promise((x) => setTimeout(x, 5));
    expect(r.image.state.restorePoint?.status).toBe('saving'); // not the old run's "ready"
    await r.image.continueInstall();
    expect(r.image.state.screen).toBe('restore-point');
    gates[1]!();
    await readyRestorePoint(r);
    await saveCopy(r.image);
    await r.image.continueInstall();
    expect(r.flashed).toEqual(['userdata', 'userdata', 'system', 'userdata']); // two stages, then this run's writes
  });

  it('not once a system write began: its error, and a reload after it, offer the restore point instead', async () => {
    const r = rig({ fail: (what, n) => what === 'flash system' && n === 0 });
    await toReceive(r);
    await toRestorePoint(r);
    await r.image.continueInstall();
    expect(r.image.state.screen).toBe('error');
    expect(r.image.canStartOver()).toBe(false);
    expect(r.progress.mark?.began).toContain('system-in-place');
    const b = rig({ dev: r.dev, store: r.store, progress: r.progress });
    expect(b.image.state).toMatchObject({ screen: 'fastboot', round: 2 });
    expect(b.image.canStartOver()).toBe(false);
  });

  it('not after the install restarted into what it wrote: the pick after it offers the restore point', async () => {
    const r = rig();
    await toReceive(r);
    await toRestorePoint(r);
    await r.image.continueInstall();
    await vi.waitFor(() => expect(r.image.state.screen).toBe('adb'));
    expect(r.image.canStartOver()).toBe(false);
    render(<ImageFlow image={r.image} app={new AppSession({ frame, connect: async () => { throw new Error('not here'); } }, true)} />);
    expect(screen.queryByRole('button', { name: 'Start over' })).toBeNull();
    // the way out is the rail's: the restore point, never a silent Back
    expect(screen.getByRole('button', { name: 'Restore the original system' })).toBeTruthy();
    expect(screen.queryByRole('button', { name: 'Back' })).toBeNull();
    expect(document.querySelector('.foot-lock')!.textContent).toBe('The Mirror’s system is changed');
  });

  it('the second fastboot screen has no silent Back: Start over says what it resets before it does', async () => {
    const r = rig();
    await toReceive(r);
    await r.image.receiveWifi();
    render(<ImageFlow image={r.image} app={new AppSession({ frame, connect: async () => { throw new Error('not here'); } }, true)} />);
    expect(screen.queryByRole('button', { name: 'Back' })).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: 'Start over' }));
    expect(screen.getByText(frame.imageFlow.inPlace!.words['inPlace.startOver'])).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: 'Keep going' }));
    expect(r.image.state).toMatchObject({ screen: 'fastboot', round: 2, startingOver: false });
    fireEvent.click(screen.getByRole('button', { name: 'Start over' }));
    act(() => { fireEvent.click(screen.getAllByRole('button', { name: 'Start over' }).at(-1)!); });
    expect(r.image.state.screen).toBe('image');
  });
});

describe('a reload', () => {
  it('after the stage resumes on receive, and after the bundle on the second fastboot, from this browser\'s copy', async () => {
    const dev = sim.device({});
    const store = memoryInPlaceStore();
    const progress = tab();
    const a = rig({ dev, store, progress });
    await toReceive(a);
    const b = rig({ dev, store, progress });
    expect(b.image.state).toMatchObject({ screen: 'receive', round: 1, changed: true });
    await b.image.receive();
    expect(b.image.state).toMatchObject({ screen: 'fastboot', round: 2 });
    const c = rig({ dev, store, progress });
    expect(c.image.state).toMatchObject({ screen: 'fastboot', round: 2, changed: true });
    await c.image.connectFastboot();
    for (let i = 0; i < 200 && c.image.state.restorePoint?.status !== 'ready'; i++) await new Promise((x) => setTimeout(x, 5));
    expect(c.image.state.restorePoint?.status).toBe('ready');
  });

  it('on the restore point, a reload asks for the copy again only if this browser has no record of one', async () => {
    const dev = sim.device({});
    const store = memoryInPlaceStore();
    const progress = tab();
    // no copy before the reload: the restore point, saved again, still waits for it
    const a = rig({ dev, store, progress });
    await toReceive(a);
    await toRestorePoint(a, 'wifi', false);
    const b = rig({ dev, store, progress });
    expect(b.image.state).toMatchObject({ screen: 'fastboot', round: 2 });
    await b.image.connectFastboot();
    await readyRestorePoint(b);
    expect(b.image.state.restorePoint?.downloaded).toBe(false);
    await b.image.continueInstall();
    expect(b.flashed).toEqual([]);
    // a copy, then a reload: the same restore point saved again goes on without asking twice
    await saveCopy(b.image);
    const c = rig({ dev, store, progress });
    await c.image.connectFastboot();
    await readyRestorePoint(c);
    expect(c.image.state.restorePoint?.downloaded).toBe(true);
    expect(c.image.state.log.join('\n')).toMatch(/a copy of it was saved from this browser before/);
    await c.image.continueInstall();
    expect(c.flashed).toEqual(['system', 'userdata']);
  });

  it('after the system write, a reload doesn\'t write the system again: it goes on from the write that didn\'t finish', async () => {
    const dev = sim.device({});
    const store = memoryInPlaceStore();
    const progress = tab();
    const a = rig({ dev, store, progress, fail: (what, n) => what === 'flash userdata' && n === 1 }); // the stage's is n 0
    await toReceive(a);
    await toRestorePoint(a);
    await a.image.continueInstall();
    expect(a.flashed).toEqual(['userdata', 'system']);
    expect(a.image.state.screen).toBe('error');
    expect(progress.mark).toMatchObject({ at: 'received', wrote: ['system-in-place'] });
    const b = rig({ dev, store, progress });
    expect(b.image.state).toMatchObject({ screen: 'fastboot', round: 2 });
    await b.image.connectFastboot();
    await readyRestorePoint(b);
    // the copy was downloaded before the reload: Continue doesn't wait for it again
    expect(b.image.state.restorePoint?.downloaded).toBe(true);
    await b.image.continueInstall();
    expect(b.flashed).toEqual(['userdata']);
    expect(b.image.state.screen).toBe('adb');
    expect(b.image.state.log.join('\n')).toMatch(/already written before this page reloaded/);
  });

  it('refuses another Mirror in the second fastboot session', async () => {
    const r = rig();
    await toReceive(r);
    await r.image.receive();
    // the page reloads with another Mirror on the cable in fastboot
    const fb = r.dev.fastboot();
    const other = { ...fb, getvar: async (n: string) => (n === 'serialno' ? '0000fake02' : fb.getvar(n)) };
    const swapped = rig({ dev: { ...r.dev, fastboot: () => other }, store: r.store, progress: r.progress });
    await swapped.image.connectFastboot();
    expect(swapped.image.state.connectError).toMatch(/isn't the device Kiln started installing on/);
    expect(swapped.image.state.screen).toBe('fastboot');
    // nothing goes on with that connection: Kiln lets go of it, so Connect again opens the right Mirror fresh
    expect(swapped.closes()).toBe(1);
  });

  it('keeps the fastboot connection a later step goes on with, and lets go of it on no other success', async () => {
    const r = rig();
    r.image.pick(RECIPE.id);
    r.image.choose();
    r.image.toFastboot();
    await r.image.connectFastboot();
    expect(r.image.state.screen).toBe('confirm');
    expect(r.closes()).toBe(0); // the warning's Continue writes over it
    r.image.understand(true);
    await r.image.flash();
    expect(r.image.state.screen).toBe('receive');
    expect(r.closes()).toBe(0); // its restart let go of it
  });
});

function captureStats() {
  const rows: Record<string, unknown>[] = [];
  vi.stubGlobal('location', { origin: 'http://127.0.0.1:5174', search: '' });
  vi.stubGlobal('fetch', async (_url: string, init: RequestInit) => {
    rows.push(JSON.parse(String(init.body)));
    throw Error('stats unavailable');
  });
  return rows;
}

describe('the way back (restore-blocks)', () => {
  async function installed() {
    const r = rig();
    await toReceive(r);
    await toRestorePoint(r);
    const zip = await saveCopy(r.image);
    await r.image.continueInstall();
    await r.image.connectAdb();
    return { r, zip };
  }

  it('redacts a restore key and serial from a storage error after reloading Undo', async () => {
    const rows = captureStats();
    try {
      const store = memoryInPlaceStore();
      const progress = tab();
      const key = { serial: FAKE_SERIAL, digest: 'ab'.repeat(32) };
      await store.putRestore(key.serial, key.digest, [{ filename: 'system', data: Uint8Array.of(1) }]);
      progress.set({ at: 'undo', image: RECIPE.id, restore: key, serial: key.serial, digest: key.digest });
      store.getRestore = async (s, d) => { throw new BackupIntegrityError('backup ' + s + '-' + d + ' lost boot for ' + s); };
      rig({ store, progress });
      await vi.waitFor(() => expect(rows.length).toBe(1));
      expect(rows[0]!.detail).toBe('BackupIntegrityError: backup <backup> lost boot for <serial>');
    } finally { vi.unstubAllGlobals(); }
  });

  it('redacts the id of a broken restore point found in this browser', async () => {
    const rows = captureStats();
    const { fake, restore } = installFakeIdb();
    try {
      const store = idbInPlaceStore('test');
      await store.putBundle('fixture', 'older-digest', Uint8Array.of(2));
      await store.putRestore(FAKE_SERIAL, 'fixture-digest', [{ filename: 'system', data: Uint8Array.of(1) }]);
      fake.rawStore('test', 'files').clear();
      await rig({ store }).image.startUndo();
      expect(rows[0]!.detail).toBe('BackupIntegrityError: backup <backup> lost restore/system');
    } finally { restore(); vi.unstubAllGlobals(); }
  });

  it.each(['fails', 'answers'])('a browser backup that %s late changes nothing once a zip was picked', async how => {
    const { r } = await installed();
    const rows = captureStats();
    try {
      const kept = (await latestRestore(r.store))!;
      const zip = await restorePointZip(RECIPE.id, kept.files);
      let late!: () => void;
      let asked = 0; // the first look at this browser's restore points, the page's own, is the late one
      const store: InPlaceStore = { ...r.store, restores: () => asked++ ? r.store.restores() : new Promise((done, failed) => {
        late = () => how === 'fails' ? failed(new BackupIntegrityError('backup lost boot')) : done([kept]);
      }) };
      const { image } = rig({ dev: r.dev, store, progress: r.progress });
      const opening = image.startUndo();
      await image.pickRestoreZip(new NodeBlob([await bytesOf(zip.blob) as Uint8Array<ArrayBuffer>]) as unknown as Blob, 'mine.zip');
      const picked = image.state.undo;
      expect(picked).toMatchObject({ at: 'start', source: expect.any(String), fileName: 'mine.zip' });
      late();
      await opening;
      expect(image.state.undo).toBe(picked);
      expect(rows).toEqual([]);
    } finally { vi.unstubAllGlobals(); }
  });

  it.each(['confirmed', 'left', 'closed', 'retry'])('counts a failed reboot only once when %s', async action => {
    const { r } = await installed();
    const rows = captureStats();
    try {
      const { image } = rig({ dev: r.dev, store: r.store, progress: r.progress, fail: (what, n) => what === 'reboot' && n === 0 });
      await image.startUndo();
      image.undoByHand();
      await image.undoFlash();
      expect(image.state.undo?.at).toBe('restart-error');
      expect(rows.length).toBe(0);
      if (action === 'confirmed') image.confirmUndoStartup();
      if (action === 'closed') window.dispatchEvent(new PageTransitionEvent('pagehide'));
      if (action === 'retry') await image.undoFlash();
      image.undoStats.leave();
      await Promise.resolve();
      expect(rows).toHaveLength(1);
      if (action === 'confirmed') expect(rows[0]).toMatchObject({ result: 'success', startup: 'confirmed' });
      else if (action === 'retry') expect(rows[0]).toMatchObject({ result: 'abandoned', last: 'written' });
      else expect(rows[0]).toMatchObject({ result: 'failure', last: 'written', detail: 'Error: the bootloader stopped answering (reboot)' });
    } finally { vi.unstubAllGlobals(); }
  });

  it('an unusable zip is one stop, and one while Kiln compares the files over USB is another, at that step', async () => {
    const { r } = await installed();
    const rows = captureStats();
    try {
      const { image } = rig({ dev: r.dev, store: r.store, progress: r.progress, hangs: (cmd) => cmd === 'getprop ro.serialno', readMs: 20 });
      await image.startUndo();
      await image.pickRestoreZip(new NodeBlob([Uint8Array.of(1, 2, 3)]) as unknown as Blob, 'my-mirror.zip');
      expect(image.state.undo).toMatchObject({ source: 'browser', error: expect.any(String) }); // the one before stays, and what was wrong shows
      await image.undoRestart();
      expect(image.state.connectError).toBeTruthy();
      image.takeRisk(true);
      await Promise.resolve();
      expect(rows).toEqual([
        expect.objectContaining({ flow: 'undo', result: 'failure', step: 'backup', reason: 'backupVerify', source: 'file' }),
        expect.objectContaining({ flow: 'undo', result: 'failure', step: 'remove', reason: 'other', last: 'backup', source: 'browser' }),
      ]);
      expect(JSON.stringify(rows)).not.toMatch(/my-mirror|fake0/);
    } finally { vi.unstubAllGlobals(); }
  });

  it('another device on the cable, with its own restore point here, goes on as the same Undo', async () => {
    const { r } = await installed();
    const kept = (await latestRestore(r.store))!;
    const other = await sha256Hex(new TextEncoder().encode('0000fake02'));
    await r.store.putRestore('0000fake02', kept.digest, kept.files.map((f) => (f.filename === 'manifest.json'
      ? { ...f, data: new TextEncoder().encode(JSON.stringify({ ...JSON.parse(new TextDecoder().decode(f.data)) as object, deviceIdHash: other, createdAt: '2099-01-01T00:00:00.000Z' })) } : f)));
    const rows = captureStats();
    try {
      const { image } = rig({ dev: r.dev, store: r.store });
      await image.startUndo();
      await image.undoRestart();
      expect(image.state.undo).toMatchObject({ at: 'start', switched: true });
      expect(rows).toEqual([]);
      image.undoByHand();
      await image.undoFlash();
      image.confirmUndoStartup();
      await Promise.resolve();
      expect(rows).toEqual([expect.objectContaining({ flow: 'undo', result: 'success', source: 'browser' })]);
      expect(JSON.stringify(rows)).not.toMatch(/fake0|2099|[0-9a-f]{32}/);
    } finally { vi.unstubAllGlobals(); }
  });

  it('a browser with no room for the picked zip doesn\'t count as a stop: the way back goes on', async () => {
    const { r, zip } = await installed();
    const rows = captureStats();
    try {
      const none = { ...memoryInPlaceStore(), putRestore: async () => { throw new DOMException('no room', 'QuotaExceededError'); } };
      const { image } = rig({ dev: r.dev, store: none });
      await image.startUndo();
      await image.pickRestoreZip(new NodeBlob([await bytesOf(zip.blob) as Uint8Array<ArrayBuffer>]) as unknown as Blob, zip.name);
      image.undoByHand();
      await image.undoFlash();
      expect(image.state.undo).toMatchObject({ at: 'startup', notKept: true });
      expect(rows).toEqual([]);
      image.confirmUndoStartup();
      await Promise.resolve();
      expect(rows).toEqual([expect.objectContaining({ result: 'success', source: 'file', check: 'accepted', startup: 'confirmed' })]);
      expect(JSON.stringify(rows)).not.toContain(zip.name);
    } finally { vi.unstubAllGlobals(); }
  });

  it('counts the fastboot way back only after the original start screen is confirmed', async () => {
    const { r } = await installed();
    const rows = captureStats();
    try {
      await r.image.startUndo();
      r.image.undoByHand();
      await r.image.undoFlash();
      expect(r.image.state.undo?.at).toBe('startup');
      expect(rows).toEqual([]);
      r.image.confirmUndoStartup();
      await Promise.resolve();
      expect(rows).toEqual([expect.objectContaining({ flow: 'undo', source: 'browser', result: 'success',
        skippedRemove: true, check: 'accepted', startup: 'confirmed', choice: 'factory' })]);
      expect(r.image.state.undo?.at).toBe('done');
    } finally { vi.unstubAllGlobals(); }
  });

  it('writes this browser\'s restore point over the blocks it changed, then a fresh userdata, so nothing the app set stays', async () => {
    const { r } = await installed();
    const device = () => r.dev.adb() as unknown as { installed?: number; owner?: string };
    expect(device().owner).toBeTruthy(); // the install made Glassworks the Device Owner
    await r.image.startUndo();
    expect(r.image.state).toMatchObject({ screen: 'undo', undo: { at: 'start', source: 'browser' } });
    await r.image.undoRestart();
    expect(r.image.state.undo).toMatchObject({ at: 'fastboot', restarted: true });
    const before = r.flashed.length;
    await r.image.undoFlash();
    expect(r.image.state.undo?.at).toBe('startup');
    expect(r.image.state.log.join('\n')).toContain('waiting for the original start screen');
    r.image.confirmUndoStartup();
    expect(r.image.state.undo?.at).toBe('done');
    expect(r.flashed.slice(before)).toEqual(['system', 'userdata']);
    expect(r.image.state.log.join('\n')).toContain('as after a factory reset');
    // the log says which checks ran: everything before the first write, fastboot's OKAY on each write, and no read-back
    expect(r.image.state.log.join('\n')).toContain('fastboot accepted every write');
    expect(r.image.state.log.join('\n')).toMatch(/not read back: fastboot can't read a partition, and after the restore the Mirror no longer lets this browser in over adb/);
    expect(device()).toMatchObject({ installed: undefined, owner: undefined }); // the fresh userdata took the app and its owner
  });

  it('a stop after its system write: a reload opens the way back again, never the install, and writes all of it again', async () => {
    const dev = sim.device({});
    const store = memoryInPlaceStore();
    const progress = tab();
    // the stage's userdata is n 0, the install's n 1, the way back's n 2
    const a = rig({ dev, store, progress, fail: (what, n) => what === 'flash userdata' && n === 1 });
    await toReceive(a);
    await toRestorePoint(a);
    await a.image.continueInstall();
    expect(progress.mark).toMatchObject({ at: 'received', wrote: ['system-in-place'] });
    const b = rig({ dev, store, progress, fail: (what) => what === 'flash userdata' });
    await b.image.startUndo();
    b.image.undoByHand();
    await b.image.undoFlash();
    expect(b.flashed).toEqual(['system']);
    b.image.confirmUndoStartup();
    expect(b.image.state.undo?.at).toBe('error');
    expect(b.closes()).toBe(1); // a failed write lets go of fastboot: Try again opens it fresh
    expect(progress.mark).toMatchObject({ at: 'undo', restore: expect.any(Object) });
    // the page reloads: the way back, on the restore point kept here
    const c = rig({ dev, store, progress });
    expect(c.image.state).toMatchObject({ screen: 'undo', changed: true });
    await vi.waitFor(() => expect(c.image.state.undo?.source).toBe('browser'));
    c.image.undoByHand();
    await c.image.undoFlash();
    expect(c.image.state.undo?.at).toBe('startup');
    expect(c.flashed).toEqual(['system', 'userdata']);
    expect(progress.mark).toBeUndefined();
  });

  it('Try again after a restart that failed writes everything again: Kiln can\'t know what happened to the device since', async () => {
    const { r } = await installed();
    const b = rig({ dev: r.dev, store: r.store, progress: r.progress, fail: (what, n) => what === 'reboot' && n === 0 });
    await b.image.startUndo();
    b.image.undoByHand();
    await b.image.undoFlash();
    expect(b.image.state.undo?.at).toBe('restart-error');
    expect(b.image.state.log).toContain('Restart unconfirmed after fastboot accepted every write');
    expect(b.closes()).toBe(1);
    expect(r.progress.mark).toMatchObject({ at: 'undo' });
    expect(b.flashed).toEqual(['system', 'userdata']);
    await b.image.undoFlash();
    expect(b.image.state.undo?.at).toBe('startup');
    expect(b.flashed).toEqual(['system', 'userdata', 'system', 'userdata']);
  });

  it('runs the frame\'s undo over adb only on the device the restore point was made on', async () => {
    const before = vi.fn(async () => {});
    const r = rig({ code: { beforeRestore: before } });
    await toReceive(r);
    await toRestorePoint(r);
    await r.image.continueInstall();
    await r.image.connectAdb();
    // another Mirror that trusts this browser, on the cable for the way back
    const other = () => { const a = r.adb(); const run = a.run.bind(a); return Object.assign(a, { run: async (c: string) => (c === 'getprop ro.serialno' ? { out: '0000fake02\n', code: 0 } : run(c)) }); };
    const swapped = rig({ dev: r.dev, store: r.store, code: { beforeRestore: before }, deps: { requestAdb: async () => other() } });
    await swapped.image.startUndo();
    await swapped.image.undoRestart();
    expect(swapped.image.state.connectError).toMatch(/another device/);
    expect(before).not.toHaveBeenCalled();
    await r.image.startUndo();
    await r.image.undoRestart();
    expect(before).toHaveBeenCalledOnce();
  });

  it('refuses a restore point that doesn\'t say which device it was made on', async () => {
    const { r } = await installed();
    const kept = (await latestRestore(r.store))!;
    const files = kept.files.map((f) => {
      if (f.filename !== 'manifest.json') return f;
      const m = JSON.parse(new TextDecoder().decode(f.data)) as Record<string, unknown>;
      delete m.deviceIdHash;
      return { ...f, data: new TextEncoder().encode(JSON.stringify(m)) };
    });
    const zip = await restorePointZip('glassworks-in-place', files);
    const fresh = rig({ dev: r.dev });
    await fresh.image.startUndo();
    await fresh.image.pickRestoreZip(new NodeBlob([await bytesOf(zip.blob) as Uint8Array<ArrayBuffer>]) as unknown as Blob, zip.name);
    fresh.image.undoByHand();
    await fresh.image.undoFlash();
    expect(fresh.image.state.undo?.refused).toMatch(/doesn't say which device/);
    expect(fresh.flashed).toEqual([]);
  });

  it('an install after the way back asks only for what the in-place install needs, not the full image\'s system.img', async () => {
    const r = rig();
    await r.image.startUndo();
    r.image.backToChoice();
    r.image.choose();
    expect(r.image.recipe.mode).toBe('in-place');
    expect(r.image.state.files).toEqual([]);
    expect(r.image.blocked() ?? '').not.toMatch(/system\.img/);
  });

  it('doesn\'t open over an install that is writing: that install keeps its screens', async () => {
    let release!: () => void;
    const r = rig();
    await toReceive(r);
    await r.image.receive();
    const slow = rig({ dev: { ...r.dev, fastboot: () => { const f = r.dev.fastboot(); return { ...f, flashBlob: async (p: string, b: Blob, on?: (x: number) => void) => { await new Promise<void>((x) => { release = x; }); await f.flashBlob(p, b, on); } }; } }, store: r.store, progress: r.progress });
    await slow.image.connectFastboot();
    await readyRestorePoint(slow);
    await saveCopy(slow.image);
    const writing = slow.image.continueInstall();
    await vi.waitFor(() => expect(release).toBeTypeOf('function'));
    await slow.image.startUndo();
    expect(slow.image.state.screen).toBe('working');
    for (let i = 0; i < 3; i++) { release(); await new Promise((x) => setTimeout(x, 5)); }
    await writing;
    expect(slow.image.state.screen).toBe('adb');
  });

  it('takes the downloaded zip in a browser that kept nothing, and refuses a damaged one', async () => {
    const { r, zip } = await installed();
    const fresh = rig({ dev: r.dev });
    await fresh.image.startUndo();
    expect(fresh.image.state.undo?.source).toBeUndefined();
    const bytes = await bytesOf(zip.blob);
    const damaged = bytes.slice();
    damaged[120] = damaged[120]! ^ 0xff; // inside the restore image's bytes
    await fresh.image.pickRestoreZip(new NodeBlob([damaged as Uint8Array<ArrayBuffer>]) as unknown as Blob, 'damaged.zip');
    expect(fresh.image.state.undo?.error).toBeTruthy();
    await fresh.image.pickRestoreZip(new NodeBlob([bytes as Uint8Array<ArrayBuffer>]) as unknown as Blob, zip.name);
    expect(fresh.image.state.undo).toMatchObject({ source: 'file', fileName: zip.name });
    fresh.image.undoByHand();
    await fresh.image.undoFlash();
    expect(fresh.image.state.undo?.at).toBe('startup');
    expect(fresh.flashed).toEqual(['system', 'userdata']);
  });
});

describe('a second install keeps the way back to the original system', () => {
  const JAR = '/system/framework/services.jar';
  const jar = (dev: InPlaceSimDevice) => dev.adb().pull!(JAR);
  const stock = async () => (await buildFakeGwsbBundle()).jarBytes;
  const key = (who: string): Partial<ImageDeps> => ({ adbKey: () => `QAAA= ${who}@test` });
  /** One whole install; returns its restore point's downloaded zip. */
  async function install(r: Rig) {
    await toReceive(r);
    await r.image.receive();
    expect(r.image.state).toMatchObject({ screen: 'fastboot', round: 2 });
    await r.image.connectFastboot();
    await readyRestorePoint(r);
    const seen = r.image.state.restorePoint?.notOriginal;
    const zip = await saveCopy(r.image);
    await r.image.continueInstall();
    await r.image.connectAdb();
    return { zip, seen };
  }
  const ANIM = '/system/media/bootanimation.zip';
  const anim = (dev: InPlaceSimDevice) => dev.adb().pull!(ANIM);
  const lululemons = (b: Uint8Array) => b.length > 0 && b.every((x) => x === 0x4c); // the simulated Mirror's own boot animation
  const picked = async (zip: { blob: Blob }) => new NodeBlob([await bytesOf(zip.blob) as Uint8Array<ArrayBuffer>]) as unknown as Blob;
  const show = (r: Rig) => render(<ImageFlow image={r.image} app={new AppSession({ frame, connect: async () => { throw new Error('not here'); } }, true)} />);
  const text = () => document.body.textContent!;
  const button = (name: string) => screen.getByRole<HTMLButtonElement>('button', { name });
  /** `store`, whose restore points under these digests can't be read. */
  const unreadable = (store: InPlaceStore, ...digests: string[]): InPlaceStore => ({ ...store, getRestore: async (s, d) => { if (digests.includes(d)) throw new Error('the disk said no'); return store.getRestore(s, d); } });
  /** Another system on the Mirror, as an update or a restore of the maker's leaves it: `bytes` as its services.jar. */
  async function replaceSystem(dev: InPlaceSimDevice, bytes: Uint8Array, bootAnimation?: Uint8Array) {
    const fb = dev.fastboot();
    const { restore } = await sim.code.build((await buildFakeGwsbBundle({ jarBytes: bytes, ...(bootAnimation ? { bootAnimation } : {}) })).bytes, { adbKey: '', userdataBytes: 0, partitionBytes: { system: await fb.partitionSize('system') }, serial: FAKE_SERIAL });
    await fb.flashBlob('system', restore);
    await fb.reboot();
  }
  /** The way back in a new page of that browser: over adb, or by hand. */
  async function back(r: Rig, over: 'adb' | 'hand' = 'adb') {
    if (over === 'adb') await r.image.undoRestart(); else r.image.undoByHand();
    if (r.image.state.undo?.refused || r.image.state.connectError) return;
    await r.image.undoFlash();
  }
  const log = (r: Rig) => r.image.state.log.join('\n');

  it.each([['the same computer', 'kiln', 'adb'], ['the same computer', 'kiln', 'hand'], ['a new key in the same browser', 'other', 'adb'], ['a new key in the same browser', 'other', 'hand']] as const)(
    'by %s (%s), then the way back over %s: lululemon\'s services.jar comes back, and both restore points stay', async (_who, k, over) => {
      const one = rig();
      const { seen: first } = await install(one);
      expect(first).toBeUndefined();
      const two = rig({ dev: one.dev, store: one.store, deps: key(k) });
      const { seen } = await install(two);
      expect(seen).toBe('kept');
      expect(await one.store.restores()).toHaveLength(2);
      const r = rig({ dev: one.dev, store: one.store });
      await r.image.startUndo();
      expect(r.image.state.undo).toEqual({ at: 'start', source: 'browser' });
      await back(r, over);
      expect(r.image.state.undo?.at).toBe('startup');
      expect(await jar(r.dev)).toEqual(await stock());
      expect(log(r)).toContain('holds the original system');
      expect(await one.store.restores()).toHaveLength(2);
    });

  it('by another computer: over USB Kiln recognizes that install, but not where its file lies, so its zip says it first', async () => {
    const one = rig();
    await install(one);
    const elsewhere = rig({ dev: one.dev, deps: key('other') });
    const { seen, zip } = await install(elsewhere);
    expect(seen).toBe('missing');
    const r = rig({ dev: one.dev, store: one.store });
    await r.image.startUndo();
    await back(r);
    expect(r.image.state.undo?.refused).toMatch(/^services\.jar on the Mirror is from a later Glassworks install, made in another browser or on another computer\..*Pick that install's ZIP too.*Nothing was changed\.$/);
    expect(r.flashed).toEqual([]);
    await r.image.startUndo();
    await r.image.pickRestoreZip(await picked(zip), 'theirs.zip');
    expect(r.image.state.undo).toMatchObject({ at: 'start', source: 'browser', helped: true });
    await back(r);
    expect(log(r)).toContain('is what an install wrote over the file this restore point holds');
    expect(r.image.state.undo?.at).toBe('startup');
    expect(await jar(r.dev)).toEqual(await stock());
  });

  it('by its buttons after an install from another computer: goes on, and the page says what wasn\'t compared', async () => {
    const one = rig();
    await install(one);
    await install(rig({ dev: one.dev, deps: key('other') }));
    const r = rig({ dev: one.dev, store: one.store });
    await r.image.startUndo();
    r.image.undoByHand();
    show(r);
    expect(text()).toContain('Kiln couldn\'t compare the Mirror\'s files, or where they\'re stored, with this restore point.');
    cleanup();
    await r.image.undoFlash();
    expect(log(r)).toMatch(/not compared: the Mirror's files as they are now, and where they lie on the partition/);
    expect(await jar(r.dev)).toEqual(await stock());
    // over USB that was compared, so the page doesn't say it
    const usb = rig();
    await install(usb);
    await usb.image.startUndo();
    await usb.image.undoRestart();
    expect(usb.image.state.undo).toMatchObject({ at: 'fastboot', compared: true });
    show(usb);
    expect(text()).not.toContain('Kiln couldn\'t compare');
  });

  it('a stopped way back, then an install from another computer: Try again puts lululemon\'s files back all the same', async () => {
    const one = rig();
    await install(one);
    const r = rig({ dev: one.dev, store: one.store, progress: tab(), fail: (what, n) => what === 'flash userdata' && n === 0 });
    await r.image.startUndo();
    await back(r, 'hand');
    expect(r.image.state.undo?.at).toBe('error');
    expect(r.flashed).toEqual(['system']);
    await install(rig({ dev: one.dev, deps: key('other') }));
    expect(await jar(one.dev)).not.toEqual(await stock());
    await r.image.undoFlash();
    expect(r.image.state.undo?.at).toBe('startup');
    expect(await jar(one.dev)).toEqual(await stock());
    expect(r.flashed).toEqual(['system', 'system', 'userdata']);
    expect(log(r)).not.toContain('not written again');
  });

  it.each([['no room', 'QuotaExceededError'], ['storage off', 'InvalidStateError']])('a browser that can\'t keep the picked zip (%s) goes back with it all the same, and says to keep it', async (_what, name) => {
    const one = rig();
    const { zip } = await install(one);
    const store: InPlaceStore = { ...memoryInPlaceStore(), putRestore: async () => { throw new DOMException('the raw browser words', name); } };
    const progress = tab();
    const r = rig({ dev: one.dev, store, progress, fail: (what, n) => what === 'flash userdata' && n === 0 });
    await r.image.startUndo();
    await r.image.pickRestoreZip(new NodeBlob([await bytesOf(zip.blob) as Uint8Array<ArrayBuffer>]) as unknown as Blob, zip.name);
    await back(r, 'hand');
    expect(r.image.state.undo).toMatchObject({ at: 'error', notKept: true });
    const page = () => render(<ImageFlow image={r.image} app={new AppSession({ frame, connect: async () => { throw new Error('not here'); } }, true)} />);
    page();
    expect(document.body.textContent).toContain('This browser couldn\'t keep this restore point. Keep the ZIP');
    expect(document.body.textContent).not.toContain('Kiln saved the restore point in this browser');
    cleanup();
    // a reload then asks for the zip again: this browser has nothing to go on with
    expect(progress.mark).toMatchObject({ at: 'undo' });
    expect(progress.mark?.restore).toBeUndefined();
    await r.image.undoFlash();
    expect(r.image.state.undo).toMatchObject({ at: 'startup', notKept: true });
    expect(await jar(r.dev)).toEqual(await stock());
    page();
    expect(document.body.textContent).toContain('Keep the ZIP until the Mirror has started again');
    expect(document.body.textContent).not.toContain('the raw browser words');
  });

  it('a later Kiln\'s patch this one doesn\'t know: refused with nothing written, and that install\'s zip is the way on', async () => {
    const one = rig();
    const first = await install(one);
    const later = await install(rig({ dev: one.dev, deps: key('other newer') }));
    for (const from of ['this browser', 'both zips in an empty one'] as const) {
      const r = rig({ dev: one.dev, ...(from === 'this browser' ? { store: one.store } : {}) });
      await r.image.startUndo();
      if (from !== 'this browser') await r.image.pickRestoreZip(new NodeBlob([await bytesOf(first.zip.blob)]) as unknown as Blob, 'first.zip');
      await back(r);
      expect(r.image.state.undo?.refused).toContain('pick that install\'s ZIP too');
      expect(r.flashed).toEqual([]);
      await r.image.startUndo(); // Pick another restore point
      await r.image.pickRestoreZip(new NodeBlob([await bytesOf(later.zip.blob)]) as unknown as Blob, 'later.zip');
      expect(r.image.state.undo).toMatchObject({ at: 'start', helped: true });
      if (from === 'this browser') continue; // the Mirror can be restored only once here
      await back(r);
      expect(r.image.state.undo?.at).toBe('startup');
      expect(await jar(r.dev)).toEqual(await stock());
    }
  });

  it('a later Kiln\'s install in between, seen by this browser\'s own second one: that zip explains it', async () => {
    const one = rig();
    await install(one);
    const between = await install(rig({ dev: one.dev, deps: key('other newer') }));
    await install(rig({ dev: one.dev, store: one.store }));
    const r = rig({ dev: one.dev, store: one.store });
    await r.image.startUndo();
    // nothing here puts the two together: neither is taken for the person, and the page names both
    expect(r.image.state.undo).toMatchObject({ at: 'start', differ: 'system', options: [{ kind: 'original' }, { kind: 'changed' }] });
    expect(r.image.state.undo?.source).toBeUndefined();
    await r.image.pickRestoreZip(new NodeBlob([await bytesOf(between.zip.blob)]) as unknown as Blob, 'between.zip');
    expect(r.image.state.undo).toMatchObject({ at: 'start', source: 'browser', helped: true });
    await back(r, 'hand');
    expect(r.image.state.undo?.at).toBe('startup');
    expect(await jar(r.dev)).toEqual(await stock());
  });

  it('only a restore point of a changed system: over USB never, as the Mirror still runs; the zip from before works in an empty browser', async () => {
    const one = rig();
    const first = await install(one);
    const second = await install(rig({ dev: one.dev, deps: key('other') }));
    const r = rig({ dev: one.dev });
    await r.image.startUndo();
    await r.image.pickRestoreZip(await picked(second.zip), 'second.zip');
    expect(r.image.state.undo).toMatchObject({ source: 'file', kind: 'changed' });
    show(r);
    expect(text()).toContain('This won\'t bring back the original system');
    expect(text()).not.toContain('puts lululemon’s system back as it was');
    expect(button('Restart over USB').disabled).toBe(true);
    cleanup();
    await r.image.undoRestart(); // nor past the button
    expect(r.image.state.undo?.at).toBe('start');
    await r.image.pickRestoreZip(await picked(first.zip), 'first.zip');
    expect(r.image.state.undo).toMatchObject({ source: 'file', fileName: 'first.zip' });
    expect(r.image.state.undo?.kind).toBeUndefined();
    await back(r);
    expect(r.image.state.undo?.at).toBe('startup');
    expect(await jar(r.dev)).toEqual(await stock());
  });

  describe('a computer that has no restore point of the original, stopped at its system write', () => {
    /** Glassworks on it from computer A, then computer B's install stops at `system`. `before`: what B's restore point holds. */
    async function stuck() {
      const one = rig();
      const first = await install(one);
      const before = await jar(one.dev);
      const b = rig({ dev: one.dev, deps: key('other'), fail: (w) => w === 'flash system' });
      await toReceive(b);
      await b.image.receive();
      await b.image.connectFastboot();
      await readyRestorePoint(b);
      const zip = await saveCopy(b.image);
      await b.image.continueInstall();
      expect(b.image.state.screen).toBe('error');
      return { dev: one.dev, store: b.store, zip, first, before };
    }
    const goesBack = async (r: Rig, before: Uint8Array) => {
      expect(r.image.state.undo).toMatchObject({ at: 'start', kind: 'changed' });
      r.image.undoByHand();
      show(r);
      expect(text()).toContain('This won\'t bring back the original system');
      expect(text()).toContain('the maker\'s setup Wi-Fi stays off');
      expect(button('Connect and restore').disabled).toBe(true);
      await r.image.undoFlash(); // not without the person's word, past the button either
      expect(r.flashed).toEqual([]);
      fireEvent.click(screen.getByRole('checkbox', { name: 'I understand that this isn\'t the original system.' }));
      expect(button('Connect and restore').disabled).toBe(false);
      await act(async () => { await r.image.undoFlash(); });
      expect(r.image.state.undo).toMatchObject({ at: 'startup', kind: 'changed' });
      expect(await jar(r.dev)).toEqual(before);
      // the pages after it don't ask for the original start screen, and say what to do next
      expect(text()).not.toContain('I see the original start screen');
      fireEvent.click(button('The Mirror started'));
      expect(text()).toContain('This isn’t its original system: install Glassworks again, and use Bluetooth for its copy step.');
      expect(text()).not.toContain('original start screen');
      cleanup();
    };

    it('in a new tab, which knows nothing of that run', async () => {
      const { dev, store, before } = await stuck();
      const r = rig({ dev, store });
      await r.image.startUndo();
      await goesBack(r, before);
    });

    it('on another computer, with the zip that run saved', async () => {
      const { dev, zip, before } = await stuck();
      const r = rig({ dev });
      await r.image.startUndo();
      await r.image.pickRestoreZip(await picked(zip), 'theirs.zip');
      await goesBack(r, before);
    });

    it('after that way back stopped too, and the tab was closed', async () => {
      const { dev, store, before } = await stuck();
      const torn = rig({ dev, store, fail: (w) => w === 'flash userdata' });
      await torn.image.startUndo();
      torn.image.undoByHand();
      torn.image.understandRestore(true);
      await torn.image.undoFlash();
      expect(torn.image.state.undo).toMatchObject({ at: 'error', kind: 'changed' });
      const r = rig({ dev, store });
      await r.image.startUndo();
      await goesBack(r, before);
    });

    it('with the zip from before Glassworks picked beside it, the original comes back instead', async () => {
      const { dev, store, first } = await stuck();
      const r = rig({ dev, store });
      await r.image.startUndo();
      await r.image.pickRestoreZip(await picked(first.zip), 'first.zip');
      expect(r.image.state.undo).toMatchObject({ source: 'file' });
      expect(r.image.state.undo?.kind).toBeUndefined();
      await back(r, 'hand');
      expect(await jar(dev)).toEqual(await stock());
    });

    it('once it runs again without Glassworks, an install knows that lululemon\'s setup Wi-Fi stays off', async () => {
      const { dev, store } = await stuck();
      const r = rig({ dev, store });
      await r.image.startUndo();
      r.image.undoByHand();
      r.image.understandRestore(true);
      await r.image.undoFlash();
      const again = rig({ dev, store });
      again.image.setWifi({ ssid: 'HomeNet', password: 'correcthorse' });
      again.image.pick(RECIPE.id);
      again.image.choose();
      again.image.toFastboot();
      await again.image.restartToFastboot();
      expect(log(again)).toContain('own Wi-Fi network is off since its earlier install');
    });
  });

  it('after several installs elsewhere, the person says which of their restore points it is', async () => {
    const one = rig();
    await install(one);
    const b = rig({ dev: one.dev, deps: key('other') });
    await install(b);
    await install(rig({ dev: one.dev, store: b.store }));
    const r = rig({ dev: one.dev, store: b.store });
    await r.image.startUndo();
    expect(r.image.state.undo).toMatchObject({ differ: 'install', options: [{ kind: 'changed' }, { kind: 'changed' }] });
    r.image.undoByHand(); // not before one is chosen
    expect(r.image.state.undo?.at).toBe('start');
    show(r);
    expect(button('Restart over USB').disabled).toBe(true);
    fireEvent.click(screen.getAllByRole('radio')[1]!);
    expect(r.image.state.undo).toMatchObject({ chosen: 1, source: 'browser', kind: 'changed' });
    fireEvent.click(button('Use buttons instead'));
    expect(r.image.state.undo?.at).toBe('fastboot');
  });

  describe('another restore point of this Mirror can\'t be used', () => {
    /** Two installs in one browser; `bad`: the store with the later one unreadable or damaged. */
    async function two(how: 'unread' | 'damaged') {
      const one = rig();
      await install(one);
      const [first] = await one.store.restores();
      const { zip } = await install(rig({ dev: one.dev, store: one.store, deps: key('other') }));
      const later = (await one.store.restores()).find((x) => x.digest !== first!.digest)!;
      const store = how === 'unread' ? unreadable(one.store, later.digest)
        : { ...one.store, getRestore: async (s: string, d: string) => (await one.store.getRestore(s, d))?.map((f) => (d === later.digest && f.filename === 'services.jar.orig' ? { ...f, data: f.data.map((x, i) => (i === 9 ? x ^ 1 : x)) } : f)) };
      return { dev: one.dev, store, zip };
    }

    it.each(['unread', 'damaged'] as const)('%s: not by the buttons without the person\'s word, and the page says why and what else goes', async (how) => {
      const { dev, store } = await two(how);
      const r = rig({ dev, store });
      await r.image.startUndo();
      expect(r.image.state.undo).toEqual({ at: 'start', source: 'browser', blocked: true });
      show(r);
      expect(text()).toContain('Another restore point here can\'t be used');
      expect(text()).not.toContain('Restore point found');
      expect(text()).not.toContain('use its buttons instead');
      expect(button('Use buttons instead').disabled).toBe(true);
      expect(button('Restart over USB').disabled).toBe(false);
      r.image.undoByHand();
      expect(r.image.state.undo?.at).toBe('start');
      // the last way out: the log, help, and the install that needs no restore point
      fireEvent.click(button('The Mirror doesn\'t start, and nothing here works'));
      expect(text()).toContain('Keep the Mirror plugged in, copy the log, and ask for help.');
      expect(text()).toContain('the original doesn\'t come back that way');
      fireEvent.click(button('Install the full image'));
      expect(r.image.state.screen).toBe('choose');
      expect(r.image.recipe.mode).not.toBe('in-place');
    });

    it('its own zip lifts that: the same files, by their SHA-256', async () => {
      const { dev, store, zip } = await two('unread');
      const r = rig({ dev, store });
      await r.image.startUndo();
      await r.image.pickRestoreZip(await picked(zip), 'later.zip');
      expect(r.image.state.undo).toMatchObject({ source: 'browser', helped: true });
      expect(r.image.state.undo?.blocked).toBeUndefined();
      await back(r, 'hand');
      expect(await jar(dev)).toEqual(await stock());
    });

    it('over USB: goes when every file was read and fits, not when one can\'t be read', async () => {
      const one = rig();
      await install(one);
      const again = (await one.store.restores())[0]!;
      await one.store.putRestore(again.serial, 'broken', [{ filename: 'manifest.json', data: new Uint8Array([1]) }, { filename: 'services.jar.orig', data: new Uint8Array([2]) }]);
      const no = rig({ dev: one.dev, store: one.store, deps: { requestAdb: async () => { const a = one.adb(); const pull = a.pull!.bind(a); return Object.assign(a, { pull: async (path: string) => { if (path === ANIM) throw new Error('Permission denied'); return pull(path); } }); } } });
      await no.image.startUndo();
      await no.image.undoRestart();
      expect(no.image.state.undo?.refused).toContain('Kiln couldn\'t read all of the Mirror\'s files');
      const r = rig({ dev: one.dev, store: one.store });
      await r.image.startUndo();
      expect(r.image.state.undo?.blocked).toBe(true);
      await back(r);
      expect(r.image.state.undo?.at).toBe('startup');
      expect(await jar(one.dev)).toEqual(await stock());
    });

    it('one that says nothing of its services.jar may hold the same: over USB only its zip lifts that, the named risk by the buttons stays', async () => {
      const one = rig();
      await install(one);
      const [first] = await one.store.restores();
      await one.store.putRestore(first!.serial, 'broken', [{ filename: 'manifest.json', data: new Uint8Array([1]) }]);
      const r = rig({ dev: one.dev, store: one.store });
      await r.image.startUndo();
      expect(r.image.state.undo).toEqual({ at: 'start', source: 'browser', blocked: true, onlyZip: true });
      show(r);
      expect(text()).toContain('pick the ZIP of that restore point');
      expect(text()).not.toContain('Or click Restart over USB'); // it would only refuse
      cleanup();
      await r.image.undoRestart();
      expect(r.image.state.undo).toMatchObject({ at: 'start', refused: expect.stringMatching(/^Pick the ZIP of the restore point this browser can't use\. It holds the same services\.jar/) });
      expect(r.flashed).toEqual([]);
      await r.image.startUndo();
      r.image.takeRisk(true);
      await back(r, 'hand');
      expect(r.image.state.undo?.at).toBe('startup');
      expect(await jar(one.dev)).toEqual(await stock());
    });

    it('a run that just stopped still goes back from fastboot: its own point is of the system it wrote over', async () => {
      const one = rig();
      await install(one);
      const [first] = await one.store.restores();
      await one.store.putRestore(first!.serial, 'broken', [{ filename: 'manifest.json', data: new Uint8Array([1]) }]);
      const two_ = rig({ dev: one.dev, store: one.store, deps: key('other'), fail: (w) => w === 'flash system' });
      await toReceive(two_);
      await two_.image.receive();
      await two_.image.connectFastboot();
      await readyRestorePoint(two_);
      await saveCopy(two_.image);
      await two_.image.continueInstall();
      await two_.image.restoreAfterError();
      expect(two_.image.state.undo).toEqual({ at: 'fastboot', restarted: false, source: 'browser', run: true });
    });
  });

  it.each(['changed', 'original'] as const)('a Mirror that doesn\'t start, an unreadable restore point beside a %s one, and no run this tab knows: never a dead end', async (kind) => {
    const one = rig();
    await install(one);
    const [first] = await one.store.restores();
    // the second install saves its restore point and stops at its system write; the tab closes
    const two_ = rig({ dev: one.dev, store: one.store, deps: key('other'), fail: (w) => w === 'flash system' });
    await toReceive(two_);
    await two_.image.receive();
    await two_.image.connectFastboot();
    await readyRestorePoint(two_);
    const zip = await saveCopy(two_.image);
    await two_.image.continueInstall();
    const second = (await one.store.restores()).find((x) => x.digest !== first!.digest)!;
    const before = kind === 'changed' ? await jar(one.dev) : await stock();
    const r = rig({ dev: one.dev, store: unreadable(one.store, kind === 'changed' ? first!.digest : second.digest) });
    await r.image.startUndo();
    if (kind === 'changed') await r.image.pickRestoreZip(await picked(zip), 'second.zip'); // no help: the bad one is the first
    expect(r.image.state.undo).toMatchObject({ blocked: true, source: expect.any(String) });
    // the risk is the person's to take, on the page and in the last look before the write
    r.image.undoByHand();
    expect(r.image.state.undo?.at).toBe('start');
    r.image.takeRisk(true);
    r.image.undoByHand();
    if (kind === 'changed') r.image.understandRestore(true);
    await r.image.undoFlash();
    expect(r.image.state.undo?.at).toBe('startup');
    expect(log(r)).toContain('the person took the risk that its system was replaced since');
    expect(await jar(one.dev)).toEqual(before);
  });

  it('the risk taken for one restore point isn\'t taken for the next', async () => {
    const one = rig();
    const { zip } = await install(one);
    await one.store.putRestore(FAKE_SERIAL, 'broken', [{ filename: 'manifest.json', data: new Uint8Array([1]) }]);
    const r = rig({ dev: one.dev, store: one.store });
    await r.image.startUndo();
    r.image.takeRisk(true);
    await r.image.pickRestoreZip(await picked(zip), 'first.zip');
    expect(r.image.state.undo?.blocked).toBe(true);
    expect(r.image.state.undo?.risk).toBeUndefined();
  });

  it('statistics: a picked zip that can\'t be used is one stop, and a file on the device that doesn\'t fit another, of the removal', async () => {
    const one = rig();
    await install(one);
    await install(rig({ dev: one.dev, deps: key('other newer') }));
    const rows = captureStats();
    try {
      const r = rig({ dev: one.dev, store: one.store });
      await r.image.startUndo();
      await r.image.pickRestoreZip(new NodeBlob([Uint8Array.of(1, 2, 3)]) as unknown as Blob, 'my-mirror.zip');
      expect(r.image.state.undo?.error).toBeTruthy(); // still on the page while Kiln compares
      await r.image.undoRestart();
      expect(r.image.state.undo?.refused).toContain('isn\'t from any install Kiln knows here');
      await Promise.resolve();
      expect(rows).toEqual([
        expect.objectContaining({ result: 'failure', step: 'backup', reason: 'backupVerify', source: 'file', detail: expect.stringMatching(/^\w*Error: /) }),
        expect.objectContaining({ result: 'failure', step: 'remove', reason: 'other', last: 'backup', source: 'browser' }),
      ]);
    } finally { vi.unstubAllGlobals(); }
  });

  it('statistics: a restore point that isn\'t whole is one stop, with the reason and nothing of its name', async () => {
    const one = rig();
    const { zip } = await install(one);
    const rows = captureStats();
    try {
      const store = memoryInPlaceStore();
      await store.putRestore(FAKE_SERIAL, 'ab'.repeat(32), [{ filename: 'manifest.json', data: new Uint8Array([1]) }]);
      const r = rig({ dev: one.dev, store });
      await r.image.startUndo();
      expect(r.image.state.undo).toMatchObject({ needs: 'first', error: expect.any(String) });
      r.image.takeRisk(true);
      await Promise.resolve();
      expect(rows).toEqual([expect.objectContaining({ flow: 'undo', result: 'failure', step: 'backup', reason: 'backupVerify', detail: 'no manifest.json that can be read' })]);
      await r.image.pickRestoreZip(await picked(zip), 'my-mirror.zip');
      r.image.takeRisk(true); // the broken one is still here
      await back(r, 'hand');
      r.image.confirmUndoStartup();
      await Promise.resolve();
      expect(rows.slice(1)).toEqual([expect.objectContaining({ result: 'success' })]);
      expect(JSON.stringify(rows)).not.toMatch(/my-mirror|fake0|(ab){8}/);
    } finally { vi.unstubAllGlobals(); }
  });

  describe('what USB refused, the buttons don\'t write', () => {
    const tabSeen = () => { let l: ReturnType<Seen['get']> = []; const s: Seen = { get: () => l, set: (x) => { l = x; } }; return s; };

    it('a file no install here explains: off after Pick another restore point and after a reload, until the zip that explains it', async () => {
      const one = rig();
      await install(one);
      const later = await install(rig({ dev: one.dev, deps: key('other newer') }));
      const seen = tabSeen();
      const r = rig({ dev: one.dev, store: one.store, seen });
      await r.image.startUndo();
      await r.image.undoRestart();
      expect(r.image.state.undo?.refused).toContain('isn\'t from any install Kiln knows here');
      const again = rig({ dev: one.dev, store: one.store, seen }); // the page reloaded
      for (const x of [r, again]) {
        await x.image.startUndo();
        expect(x.image.state.undo).toMatchObject({ at: 'start', source: 'browser', misfit: { why: 'unknown', name: 'services.jar' } });
        x.image.undoByHand();
        expect(x.image.state.undo?.at).toBe('start');
      }
      show(r);
      expect(text()).toContain('This restore point doesn\'t fit');
      expect(text()).not.toContain('use its buttons instead');
      expect(text()).not.toContain('Restore point found');
      expect(button('Use buttons instead').disabled).toBe(true);
      expect(button('Restart over USB').disabled).toBe(false); // to look again
      expect(text()).toContain('The Mirror doesn\'t start, and nothing here works'); // the last way out stays
      cleanup();
      // past the page, the last look before the write refuses too
      Object.assign(r.image.state.undo!, { at: 'fastboot' });
      await r.image.undoFlash();
      expect(r.image.state.undo?.refused).toContain('may not fit the Mirror');
      expect(r.flashed).toEqual([]);
      await r.image.startUndo();
      await r.image.pickRestoreZip(await picked(later.zip), 'later.zip');
      expect(r.image.state.undo?.misfit).toBeUndefined();
      await back(r, 'hand');
      expect(await jar(r.dev)).toEqual(await stock());
      expect(seen.get()).toEqual([]);
    });

    it('a tab that has no room for it any more: what USB refused last still counts', async () => {
      const one = rig();
      await install(one);
      await install(rig({ dev: one.dev, deps: key('other newer') }));
      sessionStorage.setItem('test:full', JSON.stringify([{ points: [], files: [] }])); // what an earlier look left there
      const full = vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => { throw new DOMException('full', 'QuotaExceededError'); });
      try {
        const seen = sessionSeen('test:full');
        const r = rig({ dev: one.dev, store: one.store, seen });
        await r.image.startUndo();
        await r.image.undoRestart();
        expect(r.image.state.undo?.refused).toContain('isn\'t from any install Kiln knows here');
        await r.image.startUndo();
        expect(r.image.state.undo).toMatchObject({ source: 'browser', misfit: { why: 'unknown', name: 'services.jar' } });
        await back(r, 'hand');
        expect(r.image.state.undo?.at).toBe('start');
        expect(r.flashed).toEqual([]);
        // a write that works again is what counts from then on
        full.mockRestore();
        const now = seen.get();
        seen.set(now);
        expect(JSON.parse(sessionStorage.getItem('test:full')!)).toEqual(now);
      } finally { full.mockRestore(); sessionStorage.removeItem('test:full'); }
    });

    it('a recognized install without its place: the buttons go, and the page says what USB found', async () => {
      const one = rig();
      await install(one);
      await install(rig({ dev: one.dev, deps: key('other') }));
      const r = rig({ dev: one.dev, store: one.store });
      await r.image.startUndo();
      await r.image.undoRestart();
      await r.image.startUndo();
      expect(r.image.state.undo?.misfit).toEqual({ why: 'unplaced', name: 'services.jar' });
      r.image.undoByHand();
      show(r);
      expect(text()).toContain('Over USB, Kiln recognized services.jar on the Mirror as a later Glassworks install\'s');
      expect(text()).not.toContain('Kiln couldn\'t compare');
      cleanup();
      await r.image.undoFlash();
      expect(log(r)).toContain('services.jar: over adb it was a later install\'s');
      expect(await jar(r.dev)).toEqual(await stock());
    });

    it('once the system was written, what was seen before says nothing any more', async () => {
      const one = rig();
      await install(one);
      await install(rig({ dev: one.dev, deps: key('other newer') }));
      const seen = tabSeen();
      const r = rig({ dev: one.dev, store: one.store, seen });
      await r.image.startUndo();
      await r.image.undoRestart();
      expect(seen.get()).toMatchObject([{ files: [{ path: JAR }] }]);
      await install(rig({ dev: one.dev, store: one.store, seen }));
      expect(seen.get()).toEqual([]);
    });

    /** `one`'s first restore point as `serial`'s own, its manifest naming `device` (none: it doesn't say). */
    async function asOf(one: Rig, serial: string, device?: string, createdAt?: string) {
      const kept = (await latestRestore(one.store))!;
      const files = kept.files.map((f) => {
        if (f.filename !== 'manifest.json') return f;
        const { deviceIdHash: _, ...m } = JSON.parse(new TextDecoder().decode(f.data)) as Record<string, unknown>;
        return { ...f, data: new TextEncoder().encode(JSON.stringify({ ...m, ...(device ? { deviceIdHash: device } : {}), ...(createdAt ? { createdAt } : {}) })) };
      });
      return { serial, digest: kept.digest, files };
    }

    it('nothing of the serial is kept for it, not even its hash', async () => {
      const one = rig();
      await install(one);
      await install(rig({ dev: one.dev, deps: key('other newer') }));
      const id = await sha256Hex(new TextEncoder().encode(FAKE_SERIAL));
      const values: string[] = [];
      // the same restore point, naming this Mirror, and kept under another serial without naming any
      for (const [serial, device] of [[FAKE_SERIAL, id], ['0000fake02', undefined]] as const) {
        sessionStorage.clear();
        const p = await asOf(one, serial, device);
        const store = memoryInPlaceStore();
        await store.putRestore(p.serial, p.digest, p.files);
        const r = rig({ dev: one.dev, store, seen: sessionSeen('test:seen') });
        await r.image.startUndo();
        await r.image.undoRestart();
        expect(r.image.state.undo?.refused).toContain('isn\'t from any install Kiln knows here');
        expect(sessionStorage.length).toBe(1);
        const value = sessionStorage.getItem('test:seen')!;
        expect(JSON.parse(value)).toEqual([{ points: [expect.stringMatching(/^[0-9a-f]{64}$/)], files: [{ path: JAR, sha256: await sha256Hex(await jar(one.dev)) }] }]);
        const manifest = p.files.find((f) => f.filename === 'manifest.json')!.data;
        for (const x of [serial, await sha256Hex(new TextEncoder().encode(serial)), id, await sha256Hex(manifest)]) expect(value.toLowerCase()).not.toContain(x.toLowerCase());
        values.push(value);
        const again = rig({ dev: one.dev, store, seen: sessionSeen('test:seen') }); // the page reloaded
        await again.image.startUndo();
        expect(again.image.state.undo?.misfit).toEqual({ why: 'unknown', name: 'services.jar', ...(device ? {} : { elsewhere: true }) });
      }
      expect(values[0]).toBe(values[1]); // the same for any device: nothing in it comes from which one it was
      sessionStorage.clear();
    });

    it('after a reload, the restore points here say which device it was: another Mirror\'s way back stays free', async () => {
      const one = rig();
      await install(one);
      await install(rig({ dev: one.dev, deps: key('other newer') }));
      const seen = tabSeen();
      const r = rig({ dev: one.dev, store: one.store, seen });
      await r.image.startUndo();
      await r.image.undoRestart();
      const other = await asOf(one, '0000fake02', await sha256Hex(new TextEncoder().encode('0000fake02')), '2099-01-01T00:00:00.000Z');
      await one.store.putRestore(other.serial, other.digest, other.files);
      const only = (serial: string): InPlaceStore => ({ ...one.store, restores: async () => (await one.store.restores()).sort((a) => (a.serial === serial ? -1 : 1)) });
      const b = rig({ dev: one.dev, store: only('0000fake02'), seen });
      await b.image.startUndo();
      expect(b.image.state.undo).toEqual({ at: 'start', source: 'browser' });
      const a = rig({ dev: one.dev, store: only(FAKE_SERIAL), seen });
      await a.image.startUndo();
      expect(a.image.state.undo?.misfit?.why).toBe('unknown');
    });

    it('compared with a picked zip only: after a reload it counts for any restore point, until the zip that explains the file', async () => {
      const one = rig();
      const first = await install(one);
      const later = await install(rig({ dev: one.dev, deps: key('other newer') }));
      const seen = tabSeen();
      const r = rig({ dev: one.dev, seen });
      await r.image.startUndo();
      await r.image.pickRestoreZip(await picked(first.zip), 'first.zip');
      await r.image.undoRestart();
      const again = rig({ dev: one.dev, seen });
      const other = await asOf(one, '0000fake02', await sha256Hex(new TextEncoder().encode('0000fake02')), '2099-01-01T00:00:00.000Z');
      await again.store.putRestore(other.serial, other.digest, other.files);
      await again.image.startUndo();
      expect(again.image.state.undo?.misfit?.why).toBe('unknown'); // nothing here says whose it was
      await again.image.pickRestoreZip(await picked(first.zip), 'first.zip');
      expect(again.image.state.undo?.misfit?.why).toBe('unknown');
      await again.image.startUndo();
      expect(again.image.state.undo?.misfit).toBeUndefined(); // now the zip does: another Mirror's
      await again.image.pickRestoreZip(await picked(later.zip), 'later.zip');
      expect(again.image.state.undo?.misfit).toBeUndefined();
      await back(again, 'hand');
      expect(await jar(again.dev)).toEqual(await stock());
      // its system was written since: what nothing here places doesn't count for it any more, after another reload either
      const after = rig({ dev: one.dev, store: again.store, seen });
      await after.image.startUndo();
      await after.image.pickRestoreZip(await picked(first.zip), 'first.zip');
      expect(after.image.state.undo?.misfit).toBeUndefined();
    });

    /** The first Mirror's refusal in `seen`, and another Mirror's restore point beside its own in `store`. */
    async function refusedBesideAnother() {
      const one = rig();
      const first = await install(one);
      await install(rig({ dev: one.dev, deps: key('other newer') }));
      const seen = tabSeen();
      const r = rig({ dev: one.dev, store: one.store, seen });
      await r.image.startUndo();
      await r.image.undoRestart();
      return { one, first, seen, a: seen.get()[0]! };
    }

    it('another Mirror compared, gone back on or installed on: what was seen on the first one stays', async () => {
      const { one, first, seen, a } = await refusedBesideAnother();
      const id = await sha256Hex(new TextEncoder().encode('0000fake02'));
      const other = await asOf(one, '0000fake02', id, '2099-01-01T00:00:00.000Z');
      const store = memoryInPlaceStore();
      await store.putRestore(other.serial, other.digest, other.files);
      const kept = (await one.store.restores())[0]!;
      await store.putRestore(kept.serial, kept.digest, (await one.store.getRestore(kept.serial, kept.digest))!);
      /** A page whose Mirror says that it is `serial`, with that one's restore points first. */
      const as = (serial: string) => rig({ dev: one.dev, seen, store: { ...store, restores: async () => (await store.restores()).sort((x) => (x.serial === serial ? -1 : 1)) },
        deps: { requestAdb: async () => { const x = one.adb(); const run = x.run.bind(x); return Object.assign(x, { run: async (c: string) => (c === 'getprop ro.serialno' ? { out: `${serial}\n`, code: 0 } : run(c)) }); } } });
      const b = as('0000fake02');
      await b.image.startUndo();
      expect(b.image.state.undo?.misfit).toBeUndefined();
      await b.image.undoRestart(); // refused too: two Mirrors, two entries
      expect(b.image.state.undo?.refused).toBeTruthy();
      expect(seen.get()).toHaveLength(2);
      expect(seen.get()[0]).toEqual(a);
      const again = as(FAKE_SERIAL); // the first one, after a reload: still refused, its zip too
      await again.image.startUndo();
      expect(again.image.state.undo?.misfit?.why).toBe('unknown');
      await again.image.pickRestoreZip(await picked(first.zip), 'first.zip');
      expect(again.image.state.undo?.misfit?.why).toBe('unknown');
      // the first one is installed on again: only its own entry goes
      const b2 = seen.get()[1]!;
      await install(rig({ dev: one.dev, store, seen }));
      expect(seen.get()).toEqual([b2]);
    });

    it.each([
      ['fails', async () => { throw new Error('the cable said no'); }],
      ['says nothing', async () => ({ out: '\n', code: 0 })],
      ['ends with an error', async () => ({ out: 'getprop: inaccessible\n', code: 1 })],
    ] as const)('the serial\'s read %s over USB: nothing is compared or saved, the first Mirror\'s refusal stays, and it asks to try again', async (_, no) => {
      const { one, seen } = await refusedBesideAnother();
      const before = structuredClone(seen.get());
      await replaceSystem(one.dev, await stock()); // the Mirror on the cable now is one the restore point would fit
      let unreadable = true;
      const reads: string[] = [], restarts: string[] = [];
      const adb = () => {
        const x = one.adb(), run = x.run.bind(x), pull = x.pull!.bind(x), restart = x.rebootToBootloader!.bind(x);
        return Object.assign(x, { run: async (c: string) => (unreadable && c === 'getprop ro.serialno' ? no() : run(c)),
          pull: async (path: string) => { reads.push(path); return pull(path); }, rebootToBootloader: async () => { restarts.push('restart'); await restart(); } });
      };
      const r = rig({ dev: one.dev, store: one.store, seen, deps: { requestAdb: async () => adb() } });
      await r.image.startUndo();
      await r.image.undoRestart();
      expect(r.image.state.connectError).toContain('couldn\'t read the Mirror\'s serial number over USB');
      expect(r.image.state).toMatchObject({ connecting: false, undo: { at: 'start', misfit: { why: 'unknown' } } });
      expect(r.image.state.undo?.checking).toBeUndefined();
      expect([reads, restarts]).toEqual([[], []]);
      expect(seen.get()).toEqual(before);
      unreadable = false;
      await r.image.undoRestart();
      expect(r.image.state.connectError).toBeUndefined();
      expect(r.image.state.undo).toMatchObject({ at: 'fastboot', compared: true });
      expect(restarts).toEqual(['restart']);
    });

    describe('what USB showed, when nothing here says on which Mirror', () => {
      const elsewhere = /services\.jar on a device (Kiln|it) looked at in this tab/;

      it.each([['unknown', 'other newer', 'didn\'t match this restore point'], ['unplaced', 'other', 'as a later Glassworks install\'s']] as const)('%s: the page doesn\'t say that it was this one, until a restore point does', async (why, by, says) => {
        const one = rig();
        const first = await install(one);
        await install(rig({ dev: one.dev, deps: key(by) }));
        const seen = tabSeen();
        const r = rig({ dev: one.dev, seen });
        await r.image.startUndo();
        await r.image.pickRestoreZip(await picked(first.zip), 'first.zip');
        await r.image.undoRestart();
        expect(r.image.state.undo?.refused).toBeTruthy();
        const more = await asOf(one, FAKE_SERIAL, await sha256Hex(new TextEncoder().encode(FAKE_SERIAL)), '2025-05-05T00:00:00.000Z');
        const again = rig({ dev: one.dev, seen });
        await again.store.putRestore(more.serial, more.digest, more.files);
        await again.image.startUndo();
        expect(again.image.state.undo?.misfit).toEqual({ why, name: 'services.jar', elsewhere: true });
        show(again);
        expect(text()).toMatch(elsewhere);
        expect(text()).toContain(says);
        expect(text()).not.toContain('services.jar on the Mirror');
        cleanup();
        if (why === 'unknown') {
          again.image.takeRisk(true);
          again.image.undoByHand();
          show(again);
          expect(text()).toContain('services.jar on a device Kiln looked at in this tab didn\'t match this restore point. Kiln only writes it because you accepted the risk.');
          expect(text()).not.toContain('services.jar on the Mirror');
          cleanup();
          await again.image.startUndo();
        }
        await again.image.pickRestoreZip(await picked(first.zip), 'first.zip'); // it says whose it was: this one's
        expect(again.image.state.undo?.misfit).toEqual({ why, name: 'services.jar' });
        show(again);
        expect(text()).toContain('services.jar on the Mirror');
        expect(text()).not.toMatch(elsewhere);
      });

      it('a restore point that names no device doesn\'t say it either', async () => {
        const one = rig();
        await install(one);
        await install(rig({ dev: one.dev, deps: key('other newer') }));
        const p = await asOf(one, '0000fake02');
        const store = memoryInPlaceStore();
        await store.putRestore(p.serial, p.digest, p.files);
        const r = rig({ dev: one.dev, store, seen: tabSeen() });
        await r.image.startUndo();
        await r.image.undoRestart();
        await r.image.startUndo();
        expect(r.image.state.undo?.misfit).toEqual({ why: 'unknown', name: 'services.jar', elsewhere: true });
      });

      it('another of its files read on this Mirror doesn\'t make it this one\'s', async () => {
        const one = rig();
        await install(one);
        const seen = tabSeen();
        seen.set([{ points: ['0'.repeat(64)], files: [{ path: '/system/media/bootanimation.zip', sha256: 'ab'.repeat(32) }] }]);
        const adb = () => { const x = one.adb(), pull = x.pull!.bind(x); return Object.assign(x, { pull: async (path: string) => { if (path !== JAR) throw new Error('the cable said no'); return pull(path); } }); };
        const r = rig({ dev: one.dev, store: one.store, seen, deps: { requestAdb: async () => adb() } });
        await r.image.startUndo();
        await r.image.undoRestart();
        expect(r.image.state.undo?.refused).toContain('may not fit the Mirror');
        const again = rig({ dev: one.dev, store: one.store, seen });
        await again.image.startUndo();
        expect(again.image.state.undo?.misfit).toEqual({ why: 'unknown', name: 'bootanimation.zip', elsewhere: true });
      });
    });

    it('two files are compared byte by byte once per visit, however often the page opens; a comparison that failed is made again', async () => {
      const one = rig();
      await install(one);
      await install(rig({ dev: one.dev, store: one.store, deps: key('other') }));
      await install(rig({ dev: one.dev, deps: key('other newer') })); // elsewhere: only the bytes can say what USB finds
      const asked: string[] = [];
      let fails = 0;
      const changedByInstall: NonNullable<InPlaceCode['changedByInstall']> = async (path, a, b) => {
        asked.push([path, await sha256Hex(a), await sha256Hex(b)].join(' '));
        if (fails-- > 0) throw new Error('out of memory');
        return sim.code.changedByInstall!(path, a, b);
      };
      const r = rig({ dev: one.dev, store: one.store, code: { changedByInstall } });
      const points = (await one.store.restores()).length;
      expect(points).toBeGreaterThan(1);
      await r.image.startUndo();
      await r.image.undoRestart();
      const first = [...asked], refused = r.image.state.undo?.refused;
      expect(refused).toBeTruthy();
      expect(first.length).toBeGreaterThan(0);
      expect(new Set(first).size).toBe(first.length); // no pair twice
      for (let i = 0; i < 3; i++) { await r.image.startUndo(); await r.image.undoRestart(); expect(r.image.state.undo?.refused).toBe(refused); }
      expect(asked).toEqual(first);
      // another file on the Mirror is another question
      const other = await stock();
      other.fill(0x33, 100, 200);
      await replaceSystem(one.dev, other);
      fails = 1;
      await r.image.startUndo();
      await r.image.undoRestart();
      const failed = asked.slice(first.length);
      expect(failed).toHaveLength(1);
      await r.image.startUndo();
      await r.image.undoRestart();
      expect(asked.slice(first.length + 1)).toContain(failed[0]);
    });

    it('a restore point of the same Mirror that wasn\'t there when USB looked doesn\'t get around it', async () => {
      const { one, seen } = await refusedBesideAnother();
      // the same original, saved by another run
      const id = await sha256Hex(new TextEncoder().encode(FAKE_SERIAL));
      const more = await asOf(one, FAKE_SERIAL, id, '2025-05-05T00:00:00.000Z');
      const r = rig({ dev: one.dev, seen, store: { ...one.store, restores: async () => [{ serial: more.serial, digest: 'more' }, ...await one.store.restores()], getRestore: async (s, d) => (d === 'more' ? more.files : one.store.getRestore(s, d)) } });
      await r.image.startUndo();
      expect(r.image.state.undo?.misfit?.why).toBe('unknown');
    });

    /** Installed, then updated (another services.jar in the same blocks) and installed again: two originals. */
    async function updatedSince() {
      const one = rig();
      await install(one);
      const updated = await stock();
      updated.fill(0x33, 100, 200);
      await replaceSystem(one.dev, updated);
      return { one, updated };
    }

    it.each(['found by USB', 'chosen by the person'] as const)('two originals, the one that fits %s, and the page reloaded in fastboot: the other one is ruled out', async (how) => {
      const { one, updated } = await updatedSince();
      await install(rig({ dev: one.dev, store: one.store }));
      const seen = tabSeen();
      const r = rig({ dev: one.dev, store: one.store, seen });
      await r.image.startUndo();
      expect(r.image.state.undo?.options).toHaveLength(2);
      const made = r.image.state.undo!.options!.map((x) => x.made);
      const old = made.indexOf([...made].sort()[0]!);
      if (how === 'chosen by the person') r.image.chooseRestore(1 - old);
      await r.image.undoRestart();
      expect(r.image.state.undo).toMatchObject({ at: 'fastboot', compared: true });
      const again = rig({ dev: one.dev, store: one.store, seen });
      await again.image.startUndo();
      again.image.chooseRestore(old);
      expect(again.image.state.undo?.misfit).toEqual({ why: 'unknown', name: 'services.jar' });
      again.image.undoByHand();
      expect(again.image.state.undo?.at).toBe('start');
      again.image.chooseRestore(1 - old);
      expect(again.image.state.undo?.misfit).toBeUndefined();
      await back(again, 'hand');
      expect(await jar(one.dev)).toEqual(updated);
      expect(seen.get()).toEqual([]);
    });

    it('recognized as made from one original: that one\'s buttons go, the other original\'s don\'t', async () => {
      const { one } = await updatedSince();
      await install(rig({ dev: one.dev, store: one.store }));
      await replaceSystem(one.dev, await stock()); // the system from before the update again, then another computer's install
      await install(rig({ dev: one.dev, deps: key('other') }));
      const seen = tabSeen();
      const r = rig({ dev: one.dev, store: one.store, seen });
      await r.image.startUndo();
      const made = r.image.state.undo!.options!.map((x) => x.made), old = made.indexOf([...made].sort()[0]!);
      await r.image.undoRestart();
      expect(r.image.state.undo?.refused).toContain('is from a later Glassworks install');
      const again = rig({ dev: one.dev, store: one.store, seen });
      await again.image.startUndo();
      again.image.chooseRestore(old);
      expect(again.image.state.undo?.misfit?.why).toBe('unplaced');
      again.image.chooseRestore(1 - old);
      expect(again.image.state.undo?.misfit?.why).toBe('unknown');
    });

    it('nothing here says whose it was, and this Mirror is written: it doesn\'t count for this one any more', async () => {
      const one = rig();
      const first = await install(one);
      await install(rig({ dev: one.dev, deps: key('other newer') }));
      const seen = tabSeen();
      const r = rig({ dev: one.dev, seen });
      await r.image.startUndo();
      await r.image.pickRestoreZip(await picked(first.zip), 'first.zip');
      await r.image.undoRestart();
      const more = await asOf(one, FAKE_SERIAL, await sha256Hex(new TextEncoder().encode(FAKE_SERIAL)), '2025-05-05T00:00:00.000Z');
      const store = memoryInPlaceStore();
      await store.putRestore(more.serial, more.digest, more.files);
      const risky = rig({ dev: one.dev, store, seen });
      await risky.image.startUndo();
      expect(risky.image.state.undo?.misfit?.why).toBe('unknown');
      risky.image.takeRisk(true);
      await back(risky, 'hand');
      expect(risky.image.state.undo?.at).toBe('startup');
      const after = rig({ dev: one.dev, store, seen });
      await after.image.startUndo();
      expect(after.image.state.undo).toEqual({ at: 'start', source: 'browser' });
    });

    it('only a restore point from after the update fits, and it isn\'t the original: the original from before is ruled out', async () => {
      const { one } = await updatedSince();
      await install(rig({ dev: one.dev })); // the first install after the update, elsewhere
      await install(rig({ dev: one.dev, store: one.store })); // and the second one here: its restore point holds a changed system
      const seen = tabSeen();
      const r = rig({ dev: one.dev, store: one.store, seen });
      await r.image.startUndo();
      const original = r.image.state.undo!.options!.findIndex((x) => x.kind === 'original'), changed = 1 - original;
      await r.image.undoRestart();
      expect(r.image.state.undo?.refused).toContain('doesn\'t hold the original system');
      const again = rig({ dev: one.dev, store: one.store, seen });
      for (const x of [r, again]) {
        await x.image.startUndo();
        x.image.chooseRestore(original);
        expect(x.image.state.undo?.misfit).toEqual({ why: 'unknown', name: 'services.jar' });
        x.image.undoByHand();
        expect(x.image.state.undo?.at).toBe('start');
        x.image.chooseRestore(changed);
        expect(x.image.state.undo?.misfit).toBeUndefined();
      }
      expect(r.flashed).toEqual([]);
    });

    it('a second try over USB that can\'t read the file refuses too: only the same file, read again, says that it fits', async () => {
      const { one, seen } = await refusedBesideAnother();
      let read = false;
      const adb = () => { const x = one.adb(); const pull = x.pull!.bind(x); return Object.assign(x, { pull: async (path: string) => { if (!read) throw new Error('the cable said no'); return pull(path); } }); };
      const r = rig({ dev: one.dev, store: one.store, seen, deps: { requestAdb: async () => adb() } });
      await r.image.startUndo();
      await r.image.undoRestart();
      expect(r.image.state.undo).toMatchObject({ at: 'start', refused: expect.stringContaining('may not fit the Mirror') });
      expect(seen.get()).toHaveLength(1);
      // the file it is now is one the restore point records: put back meanwhile, say
      await replaceSystem(one.dev, await stock());
      read = true;
      await r.image.startUndo();
      await r.image.undoRestart();
      expect(r.image.state.undo).toMatchObject({ at: 'fastboot', compared: true });
      expect(r.image.state.undo?.misfit).toBeUndefined();
    });

    it('the Mirror stopped starting after that, and the zip that explains the file is lost: by the buttons once the person took the risk', async () => {
      const { one, seen } = await refusedBesideAnother();
      const r = rig({ dev: one.dev, store: one.store, seen });
      await r.image.startUndo();
      show(r);
      expect(button('Use buttons instead').disabled).toBe(true);
      const box = screen.getByRole('checkbox', { name: /no longer starts, and I accept the risk/ });
      act(() => { fireEvent.click(box); });
      expect(button('Use buttons instead').disabled).toBe(false);
      act(() => { fireEvent.click(button('Use buttons instead')); });
      expect(r.image.state.undo).toMatchObject({ at: 'fastboot', risk: true });
      expect(text()).toContain('Kiln only writes it because you accepted the risk');
      expect(text()).not.toContain('So Kiln doesn\'t write it');
      expect(r.image.state.undo?.misfit?.why).toBe('unknown');
      cleanup();
      await r.image.undoFlash();
      expect(r.image.state.undo?.at).toBe('startup');
      expect(log(r)).toContain('services.jar: over adb it wasn\'t one this restore point\'s system records. The person took the risk');
      expect(await jar(one.dev)).toEqual(await stock());
      expect(seen.get()).toEqual([]);
    });
  });

  describe('another Mirror on the cable', () => {
    /** Mirror A's way back open in a browser that also has a restore point of the Mirror on the cable. `own`: only of A. */
    async function twoMirrors(own = false) {
      const one = rig();
      await install(one);
      const kept = (await latestRestore(one.store))!;
      const other = await sha256Hex(new TextEncoder().encode('0000fake02'));
      await one.store.putRestore('0000fake02', kept.digest, kept.files.map((f) => (f.filename === 'manifest.json'
        ? { ...f, data: new TextEncoder().encode(JSON.stringify({ ...JSON.parse(new TextDecoder().decode(f.data)) as object, deviceIdHash: other, createdAt: '2099-01-01T00:00:00.000Z' })) } : f)));
      const store: InPlaceStore = own ? { ...one.store, restores: async () => (await one.store.restores()).filter((x) => x.serial !== FAKE_SERIAL) } : one.store;
      return { dev: one.dev, store };
    }

    it.each(['adb', 'hand'] as const)('over %s: Kiln stops, says so and shows that one\'s restore point; nothing goes on by itself', async (over) => {
      const { dev, store } = await twoMirrors();
      const r = rig({ dev, store });
      await r.image.startUndo();
      await back(r, over);
      expect(r.image.state.undo).toEqual({ at: 'start', source: 'browser', switched: true });
      expect(r.image.state.connecting).toBe(false);
      expect(r.flashed).toEqual([]);
      expect(dev.adb()).toBeTruthy();
      show(r);
      expect(text()).toContain('This is another device');
      cleanup();
      await back(r, over); // looked at, and gone on with
      expect(r.image.state.undo?.at).toBe('startup');
      expect(await jar(dev)).toEqual(await stock());
    });

    it.each(['adb', 'hand'] as const)('over %s, while a way back is under way on the first: refused, and that one stays', async (over) => {
      const { dev, store } = await twoMirrors();
      const a = (await store.restores()).find((x) => x.serial === '0000fake02')!;
      const progress = tab();
      progress.set({ at: 'undo', image: RECIPE.id, serial: a.serial, digest: 'any', restore: a });
      const rows = captureStats();
      const r = rig({ dev, store, progress });
      await vi.waitFor(() => expect(r.image.state.undo?.source).toBe('browser'));
      if (over === 'adb') await r.image.undoRestart(); else { r.image.undoByHand(); await r.image.undoFlash(); }
      await Promise.resolve();
      vi.unstubAllGlobals();
      expect(rows).toEqual([expect.objectContaining({ result: 'failure', step: over === 'adb' ? 'remove' : 'restore', last: 'written' })]);
      expect(JSON.stringify(rows)).not.toContain('fake0');
      expect(r.image.state.connectError).toContain('made on another device');
      expect(r.image.state.undo).toMatchObject({ source: 'browser' });
      expect(r.image.state.undo?.switched).toBeUndefined();
      expect(r.flashed).toEqual([]);
      expect(progress.mark?.serial).toBe('0000fake02');
    });

    it('with none of its own, the other\'s is refused by its serial', async () => {
      const { dev, store } = await twoMirrors(true);
      const no = rig({ dev, store });
      await no.image.startUndo();
      no.image.undoByHand();
      await no.image.undoFlash();
      expect(no.image.state.undo?.refused).toContain('was made on another device');
      expect(no.flashed).toEqual([]);
    });
  });

  it('after a reload, a way back that had begun still says that nothing was compared, and claims nothing about a stopped install', async () => {
    const one = rig();
    await install(one);
    const progress = tab();
    const r = rig({ dev: one.dev, store: one.store, progress, fail: (w) => w === 'flash userdata' });
    await r.image.startUndo();
    await back(r, 'hand');
    expect(r.image.state.undo?.at).toBe('error');
    const again = rig({ dev: one.dev, store: one.store, progress });
    await vi.waitFor(() => expect(again.image.state.undo).toEqual({ at: 'start', source: 'browser' }));
    again.image.undoByHand();
    show(again);
    expect(text()).toContain('Kiln couldn\'t compare the Mirror\'s files');
    cleanup();
    await again.image.undoFlash();
    expect(again.image.state.undo?.at).toBe('startup');
    expect(log(again)).not.toContain('right before the write that stopped');
  });

  it('while the device is being compared, no other zip can be picked', async () => {
    const one = rig();
    const { zip } = await install(one);
    let go = () => {};
    const r = rig({ dev: one.dev, store: one.store, deps: { requestAdb: async () => { const a = one.adb(); const pull = a.pull!.bind(a); return Object.assign(a, { pull: async (x: string) => { await new Promise<void>((y) => { go = y; }); return pull(x); } }); } } });
    await r.image.startUndo();
    show(r);
    let end!: Promise<void>;
    act(() => { end = r.image.undoRestart(); });
    await vi.waitFor(() => expect(r.image.state.undo?.checking).toBe(true));
    await act(async () => {});
    expect(document.querySelector<HTMLInputElement>('input[type=file]')!.disabled).toBe(true);
    await r.image.pickRestoreZip(await picked(zip), 'other.zip');
    expect(r.image.state.undo?.fileName).toBeUndefined();
    await act(async () => { const all = setInterval(() => go(), 1); await end; clearInterval(all); });
    expect(r.image.state.undo?.at).toBe('fastboot');
  });

  describe('every file of a restore point counts', () => {
    it('lululemon\'s services.jar beside our boot animation, or a torn one, isn\'t the original, and the page says what stays', async () => {
      for (const animation of ['ours', 'torn'] as const) {
        const one = rig({ dev: sim.device({ animation }) });
        const { seen } = await install(one);
        expect(seen).toBe('partly');
        const r = rig({ dev: one.dev, store: one.store });
        await r.image.startUndo();
        expect(r.image.state.undo).toEqual({ at: 'start', source: 'browser', kind: 'partly' });
        show(r);
        expect(text()).toContain('Everything but the boot animation');
        expect(text()).not.toContain('Restore point found');
        cleanup();
        await back(r); // over USB too
        expect(r.image.state.undo).toMatchObject({ at: 'startup', kind: 'partly' });
        expect(await jar(one.dev)).toEqual(await stock());
        expect(log(r)).not.toContain('puts back the original bootanimation.zip');
        expect(log(r)).toContain('puts back bootanimation.zip as this restore point found it, not the original');
      }
    });

    it('a later one with a torn animation never goes before the first one', async () => {
      const one = rig();
      await install(one);
      const torn = rig({ dev: sim.device({ animation: 'torn' }) });
      const { zip } = await install(torn);
      const r = rig({ dev: one.dev, store: one.store });
      await r.image.startUndo();
      await r.image.pickRestoreZip(await picked(zip), 'torn.zip');
      expect(r.image.state.undo?.kind).toBeUndefined();
      await back(r, 'hand');
      expect(lululemons(await anim(one.dev))).toBe(true);
    });

    it('a first install that left the animation alone and a later one that changed it: the page says that it stays', async () => {
      const one = rig({ deps: key('leave') });
      await install(one);
      const { seen } = await install(rig({ dev: one.dev, store: one.store, deps: key('other') }));
      expect(seen).toBe('kept');
      const r = rig({ dev: one.dev, store: one.store });
      await r.image.startUndo();
      expect(r.image.state.undo).toMatchObject({ source: 'browser', kind: 'partly' });
      await back(r);
      expect(log(r)).toContain('not put back: /system/media/bootanimation.zip');
      expect(await jar(one.dev)).toEqual(await stock());
      expect(lululemons(await anim(one.dev))).toBe(false);
    });

    it('nothing here says so, but the Mirror does: read over USB, the animation of another computer\'s install', async () => {
      const dev = sim.device({ animation: 'ours' });
      const one = rig({ dev, deps: key('leave') });
      await install(one);
      const r = rig({ dev, store: one.store });
      await r.image.startUndo();
      expect(r.image.state.undo).toEqual({ at: 'start', source: 'browser', bare: true });
      show(r);
      expect(text()).toContain('This restore point holds no boot animation.');
      cleanup();
      await r.image.undoRestart();
      expect(r.image.state.undo).toMatchObject({ at: 'fastboot', kind: 'partly' });
      expect(r.image.state.undo?.bare).toBeUndefined();
    });
  });

  it('a zip picked while this browser\'s own are still being read stays the one that counts', async () => {
    const one = rig();
    const { zip } = await install(one);
    let go = () => {};
    const store: InPlaceStore = { ...memoryInPlaceStore(), restores: async () => { await new Promise<void>((x) => { go = x; }); return []; } };
    const r = rig({ dev: one.dev, store });
    const reading = r.image.startUndo();
    await vi.waitFor(() => expect(r.image.state.undo?.checking).toBe(true));
    const slow = go;
    store.restores = async () => [];
    await r.image.pickRestoreZip(await picked(zip), 'mine.zip');
    slow();
    await reading;
    expect(r.image.state.undo).toMatchObject({ source: 'file', fileName: 'mine.zip' });
  });

  it('stock again, an update, then a new install: the updated original comes back, not the one before it', async () => {
    const one = rig();
    const first = await install(one);
    const r = rig({ dev: one.dev, store: one.store });
    await r.image.startUndo();
    await back(r);
    // the update: another services.jar at the same size, written over the old one's blocks as the simulated device has it
    const updated = await stock();
    updated.fill(0x33, 100, 200);
    await replaceSystem(one.dev, updated);
    expect(await jar(one.dev)).toEqual(updated);
    const { seen } = await install(rig({ dev: one.dev, store: one.store }));
    expect(seen).toBeUndefined();
    // both are originals: no date picks one. The person can, and over USB the Mirror's own file does
    for (const wrong of [false, true]) {
      const last = rig({ dev: one.dev, store: one.store });
      await last.image.startUndo();
      expect(last.image.state.undo).toMatchObject({ at: 'start', differ: 'system', options: [{ kind: 'original' }, { kind: 'original' }] });
      show(last);
      expect(text()).toContain('Which restore point fits?');
      expect(screen.getAllByRole('radio').every((x) => x.getAttribute('aria-checked') === 'false')).toBe(true);
      expect(button('Use buttons instead').disabled).toBe(true);
      cleanup();
      if (wrong) last.image.chooseRestore(0); // what the Mirror says goes before what the person took
      await last.image.undoRestart();
      expect(last.image.state.undo).toMatchObject({ at: 'fastboot', source: 'browser', compared: true });
      if (!wrong) continue;
      await last.image.undoFlash();
      expect(last.image.state.undo?.at).toBe('startup');
      expect(await jar(one.dev)).toEqual(updated);
    }
    void first;
  });

  it('two originals the Mirror can\'t tell apart: it asks after looking, and goes on with the one the person names', async () => {
    const one = rig();
    await install(one);
    const [first] = await one.store.restores();
    // the same files again, in other blocks: the maker's system written anew, then Glassworks
    const files = (await one.store.getRestore(first!.serial, first!.digest))!;
    const manifest = JSON.parse(new TextDecoder().decode(files.find((f) => f.filename === 'manifest.json')!.data)) as { createdAt: string; kiln?: unknown; servicesJar: { extents: { physical: number }[] } };
    manifest.servicesJar.extents = manifest.servicesJar.extents.map((e) => ({ ...e, physical: e.physical + 4096 * 1000 }));
    manifest.createdAt = '2020-01-01T00:00:00.000Z'; // made later, by a clock that is wrong
    await one.store.putRestore(first!.serial, 'moved', files.map((f) => (f.filename === 'manifest.json' ? { ...f, data: new TextEncoder().encode(JSON.stringify(manifest)) } : f)));
    const r = rig({ dev: one.dev, store: one.store });
    await r.image.startUndo();
    expect(r.image.state.undo).toMatchObject({ differ: 'place' });
    const rows = captureStats();
    await r.image.pickRestoreZip(new NodeBlob([Uint8Array.of(1, 2, 3)]) as unknown as Blob, 'my-mirror.zip');
    await r.image.undoRestart();
    await Promise.resolve();
    vi.unstubAllGlobals();
    expect(rows).toHaveLength(1); // the zip; a question isn't a stop, also with what was wrong with the zip still on the page
    expect(r.image.state.undo).toMatchObject({ at: 'start', fitAll: true });
    expect(r.image.state.undo?.source).toBeUndefined();
    show(r);
    expect(text()).toContain('Kiln couldn\'t tell from the files on the Mirror.');
    expect(button('Restart over USB').disabled).toBe(true);
    const which = r.image.state.undo!.options!.findIndex((x) => !x.made.startsWith('2020'));
    fireEvent.click(screen.getAllByRole('radio')[which]!);
    expect(button('Restart over USB').disabled).toBe(false);
    cleanup();
    await back(r);
    expect(r.image.state.undo?.at).toBe('startup');
    expect(await jar(one.dev)).toEqual(await stock());
  });

  it('a restore point Kiln can\'t tell is refused, and one that got past the first screen is refused before the first write', async () => {
    const one = rig();
    await install(one);
    const odd = { ...sim.code, restoreOrigin: { ...sim.code.restoreOrigin!, of: async () => 'unknown' as const } };
    const r = rig({ dev: one.dev, store: one.store, code: odd });
    await r.image.startUndo();
    expect(r.image.state.undo).toMatchObject({ at: 'start', needs: 'first', error: expect.stringContaining('Kiln can\'t tell what system this restore point holds') });
    // the answer changes between the first screen and the write: the last look still refuses
    const changed = rig({ dev: one.dev, store: one.store });
    await changed.image.startUndo();
    (changed.image as unknown as { undoPoint: { as: string } }).undoPoint.as = 'changed';
    changed.image.undoByHand();
    await changed.image.undoFlash();
    expect(changed.image.state.undo?.refused).toContain('so it won\'t write it');
    expect(changed.flashed).toEqual([]);
    expect(changed.progress.mark?.at).not.toBe('undo');
  });

  it('a damaged first one: a newer changed one is never offered as if nothing were wrong, and by the buttons only once the person took the risk', async () => {
    const one = rig();
    await install(one);
    const [first] = await one.store.restores();
    await install(rig({ dev: one.dev, store: one.store }));
    const read = one.store.getRestore;
    const store: InPlaceStore = { ...one.store, getRestore: async (s, d) => { if (d === first!.digest) throw new Error('its files are damaged'); return read(s, d); } };
    const r = rig({ dev: one.dev, store });
    await r.image.startUndo();
    expect(r.image.state.undo).toEqual({ at: 'start', source: 'browser', kind: 'changed', blocked: true });
    expect(log(r)).toContain('its files are damaged');
    r.image.undoByHand();
    await r.image.undoRestart();
    expect(r.image.state.undo?.at).toBe('start');
    show(r);
    // no way is named that isn't there: over USB a changed one never goes
    expect(text()).not.toContain('Or click Restart over USB');
    expect(button('Restart over USB').disabled).toBe(true);
    expect(button('Use buttons instead').disabled).toBe(true);
    fireEvent.click(screen.getByRole('checkbox', { name: /^The Mirror no longer starts, and I accept the risk/ }));
    fireEvent.click(button('Use buttons instead'));
    expect(r.image.state.undo?.at).toBe('fastboot');
  });

  it('says that it is checking, not that nothing is saved, while it reads what this browser has', async () => {
    const one = rig();
    await install(one);
    const r = rig({ dev: one.dev, store: one.store });
    const reading = r.image.startUndo();
    render(<ImageFlow image={r.image} app={new AppSession({ frame, connect: async () => { throw new Error('not here'); } }, true)} />);
    expect(screen.getByRole('status').textContent).toBe('Check the restore point');
    expect(document.body.textContent).not.toContain('This browser doesn\'t have one saved');
    await act(async () => { await reading; });
    expect(document.body.textContent).toContain('Restore point found');
  });

  it('says that it is checking while it reads and compares the device: over USB, before the first write, at Try again and after a reload', async () => {
    const one = rig();
    await install(one);
    // the device's answers wait until the test lets them go
    let go: (() => void)[] = [];
    const held = { on: false };
    const gate = async () => { if (held.on) await new Promise<void>((x) => go.push(x)); };
    const progress = tab();
    let failed = false;
    const r = rig({ dev: one.dev, store: one.store, progress, deps: {
      requestAdb: async () => { const a = one.adb(); const pull = a.pull!.bind(a); return Object.assign(a, { pull: async (...x: Parameters<typeof pull>) => { await gate(); return pull(...x); } }); },
      requestFastboot: async () => { const fb = one.dev.fastboot(); return { ...fb, partitionSize: async (x: string) => { await gate(); return fb.partitionSize(x); },
        flashBlob: async (what: string, b: Blob, on?: (x: number) => void) => { if (what === 'userdata' && !failed) { failed = true; throw new Error('the cable came out'); } await fb.flashBlob(what, b, on); } }; },
    } });
    const app = () => new AppSession({ frame, connect: async () => { throw new Error('not here'); } }, true);
    await r.image.startUndo();
    render(<ImageFlow image={r.image} app={app()} />);
    /** Runs `what` with the device's answers held: the page says it is checking from the first one until they came. */
    const seen = async (what: () => Promise<void>) => {
      held.on = true;
      let end!: Promise<void>;
      act(() => { end = what(); });
      await vi.waitFor(() => expect(go.length).toBeGreaterThan(0));
      await act(async () => {});
      expect(screen.getAllByRole('status').map((x) => x.textContent)).toContain('Check the restore point');
      expect(document.body.textContent).not.toContain('Pick the Mirror');
      held.on = false;
      await act(async () => { go.forEach((x) => x()); go = []; await end; });
      expect(r.image.state.undo?.checking).toBeUndefined();
    };
    await seen(() => r.image.undoRestart());
    expect(r.image.state.undo?.at).toBe('fastboot');
    await seen(() => r.image.undoFlash());
    expect(r.image.state.undo?.at).toBe('error');
    await seen(() => r.image.undoFlash());
    expect(r.image.state.undo?.at).toBe('startup');
    cleanup();
    progress.set({ at: 'undo', image: RECIPE.id, serial: FAKE_SERIAL, digest: 'any', restore: (await one.store.restores())[0]! });
    // a reload: never "this browser doesn't have one saved" while it still reads the one it has
    const again = rig({ dev: one.dev, store: one.store, progress });
    expect(again.image.state.undo).toEqual({ at: 'start', checking: true });
    render(<ImageFlow image={again.image} app={app()} />);
    expect(document.body.textContent).not.toContain('This browser doesn\'t have one saved');
    await act(async () => { await vi.waitFor(() => expect(again.image.state.undo).toEqual({ at: 'start', source: 'browser' })); });
  });

  it('after a stopped install and a reload, a restore point that can\'t be read says why', async () => {
    const one = rig({ fail: (w) => w === 'flash userdata' && one_.n++ === 1 });
    const one_ = { n: 0 };
    await toReceive(one);
    await toRestorePoint(one);
    await one.image.continueInstall();
    expect(one.image.state.screen).toBe('error');
    const store: InPlaceStore = { ...one.store, getBundle: async () => undefined, getRestore: async () => { throw new Error('its files are damaged'); } };
    const r = rig({ dev: one.dev, store, progress: one.progress });
    await r.image.connectFastboot();
    await vi.waitFor(() => { expect(r.image.state.bundleLost).toBe('restore'); });
    await r.image.restoreAfterError();
    expect(r.image.state.undo).toEqual({ at: 'start', error: 'its files are damaged' });
  });

  describe('two originals with the same services.jar and another boot animation', () => {
    /** Two installs in one browser, over the maker's two animations; `now`: the Mirror's animation since. */
    async function both(now: (old: Uint8Array, updated: Uint8Array) => Uint8Array) {
      const one = rig();
      await install(one);
      const jarNow = await stock();
      const old = new Uint8Array(8192).fill(0x4c), updated = old.slice();
      updated[100] = 1;
      await replaceSystem(one.dev, jarNow, updated);
      expect(await anim(one.dev)).toEqual(updated);
      expect((await install(rig({ dev: one.dev, store: one.store }))).seen).toBeUndefined();
      const there = now(old, updated);
      await replaceSystem(one.dev, jarNow, there);
      const reads: string[] = [];
      const adb = (no?: string) => ({ requestAdb: async () => { const a = one.adb(); const pull = a.pull!.bind(a); return Object.assign(a, { pull: async (path: string) => { reads.push(path); if (path === no) throw new Error('Permission denied'); return pull(path); } }); } });
      const open = async (no?: string) => {
        const r = rig({ dev: one.dev, store: one.store, deps: adb(no) });
        await r.image.startUndo();
        expect(r.image.state.undo).toMatchObject({ differ: 'file', options: [{ kind: 'original' }, { kind: 'original' }] });
        await r.image.undoRestart();
        return r;
      };
      return { dev: one.dev, there, reads, open };
    }

    it.each(['old', 'updated'] as const)('over USB the Mirror\'s animation says which: the %s one', async (which) => {
      const { dev, there, reads, open } = await both((old, updated) => (which === 'old' ? old : updated));
      const r = await open();
      expect(r.image.state.undo).toMatchObject({ at: 'fastboot', source: 'browser', compared: true });
      expect(r.image.state.undo?.options).toBeUndefined();
      expect(reads).toEqual([JAR, ANIM]); // each once
      await r.image.undoFlash();
      expect(r.image.state.undo?.at).toBe('startup');
      expect(await anim(dev)).toEqual(there);
    });

    it('asks when it can\'t be read, and refuses when it\'s neither one\'s', async () => {
      const { open } = await both((old) => old);
      const asks = await open(ANIM);
      expect(asks.image.state.undo).toMatchObject({ at: 'start', fitAll: true, options: [{}, {}] });
      expect(asks.image.state.undo?.source).toBeUndefined();
      const none = await both((old) => old.slice().fill(0x4c, 0, 8192).fill(2, 50, 60));
      const r = await none.open();
      expect(r.image.state.undo?.refused).toContain('bootanimation.zip');
      expect(r.image.state.undo?.at).toBe('start');
      expect(r.flashed).toEqual([]);
    });
  });

  describe('restore points with the same services.jar in other blocks', () => {
    /** A restore point of this Mirror as an install made it when services.jar and the boot animation lay somewhere else: every check in fastboot passes. */
    async function moved(createdAt: string, by = 4096 * 1000, bytes?: Uint8Array) {
      const jarBytes = bytes ?? await stock();
      const b = await buildFakeGwsbBundle({ jarBytes, bootAnimation: new Uint8Array(8192).fill(0x4c) });
      const meta = structuredClone(b.meta) as { fiemap: { extents: { physical: number; block: number }[] }; bootAnimation: { fiemap: { extents: { physical: number; block: number }[] } } };
      for (const e of [...meta.fiemap.extents, ...meta.bootAnimation.fiemap.extents]) { e.physical += by; e.block += by / 4096; }
      const bundle = (await buildFakeGwsbBundle({ jarBytes, metaPatch: { fiemap: meta.fiemap, bootAnimation: meta.bootAnimation } })).bytes;
      const { restore, manifest, files } = await sim.code.build(bundle, { adbKey: 'QAAA= kiln@test', userdataBytes: 0, partitionBytes: { system: await sim.device({}).fastboot().partitionSize('system') }, serial: FAKE_SERIAL });
      const kept = [{ filename: 'restore-services.sparse', data: await bytesOf(restore) }, ...Object.entries(files ?? {}).map(([filename, data]) => ({ filename, data }))];
      const whole = { ...manifest, createdAt, deviceIdHash: await sha256Hex(new TextEncoder().encode(FAKE_SERIAL)), kiln: { files: await recordRestoreFiles(kept) } };
      return [kept[0]!, { filename: 'manifest.json', data: new TextEncoder().encode(JSON.stringify(whole)) }, ...kept.slice(1)];
    }
    const LATER = '2099-01-01T00:00:00.000Z';
    /** This browser with the other one under the bundle's own digest, listed first; then an install, whose own goes beside it. `fail`: where that one stops. */
    async function beside(o: Parameters<typeof rig>[0] = {}) {
      const { restore } = installFakeIdb();
      const store = idbInPlaceStore('test');
      const digest = await sha256Hex(await stock());
      expect(await store.putRestore(FAKE_SERIAL, digest, await moved(LATER))).toBe(digest);
      const progress = tab();
      const r = rig({ store, progress, ...o });
      await toReceive(r);
      await r.image.receive();
      await r.image.connectFastboot();
      await readyRestorePoint(r);
      await saveCopy(r.image);
      await r.image.continueInstall();
      expect((await store.restores()).map((x) => x.digest)).toEqual([digest, `${digest}.2`]);
      return { r, store, progress, digest, restore };
    }
    const stops = { appInstall: async () => { throw new Error('pm install failed'); } };
    const comesBack = async (r: Rig) => {
      await back(r, r.image.state.undo?.at === 'fastboot' ? 'adb' : 'hand');
      expect(r.image.state.undo?.at).toBe('startup');
      expect(await jar(r.dev)).toEqual(await stock());
      expect(lululemons(await anim(r.dev))).toBe(true);
    };

    it.each(['in this page', 'after a reload'] as const)('a stop in the app\'s install %s goes back with this run\'s own, not the one made last', async (when) => {
      const { r: a, store, progress, digest, restore } = await beside({ code: stops });
      try {
        expect(progress.mark).toMatchObject({ at: 'flashed', digest, point: `${digest}.2` });
        const r = when === 'in this page' ? a : rig({ dev: a.dev, store, progress, code: stops });
        await r.image.connectAdb();
        expect(r.image.state).toMatchObject({ screen: 'error', work: { step: 'app-install' } });
        await r.image.restoreAfterError();
        expect(r.image.state.undo).toMatchObject({ at: 'start', source: 'browser', run: true });
        await comesBack(r);
      } finally { restore(); }
    });

    it('a bundle lost after a write, and a reload: this run\'s own too', async () => {
      const { r: a, store, progress, digest, restore } = await beside({ fail: (what, n) => what === 'flash userdata' && n === 1 });
      try {
        expect(progress.mark).toMatchObject({ at: 'received', point: `${digest}.2`, wrote: ['system-in-place'] });
        progress.mark = { ...progress.mark!, bundle: '0'.repeat(64) };
        const r = rig({ dev: a.dev, store, progress });
        await r.image.connectFastboot();
        await vi.waitFor(() => { expect(r.image.state).toMatchObject({ screen: 'error', bundleLost: 'restore' }); });
        await r.image.restoreAfterError();
        expect(r.image.state.undo).toMatchObject({ at: 'fastboot', source: 'browser', run: true });
        await r.image.undoFlash();
        expect(r.image.state.undo?.at).toBe('startup');
        expect(await jar(r.dev)).toEqual(await stock());
      } finally { restore(); }
    });

    it.each(['both read', 'one unreadable'] as const)('a mark from before it named its restore point, %s: Kiln takes none by its date', async (how) => {
      const { r: a, store, progress, digest, restore } = await beside({ code: stops });
      try {
        const { point: _, ...old } = progress.mark!;
        progress.mark = old;
        const r = rig({ dev: a.dev, store: how === 'both read' ? store : unreadable(store, `${digest}.2`), progress, code: stops });
        await r.image.connectAdb();
        await r.image.restoreAfterError();
        expect(r.image.state.undo?.run).toBeUndefined();
        if (how === 'both read') {
          expect(r.image.state.undo).toMatchObject({ at: 'start', differ: 'place', options: [{ kind: 'original' }, { kind: 'original' }] });
          expect(r.image.state.undo?.source).toBeUndefined();
          await r.image.undoRestart();
          expect(r.image.state.undo).toMatchObject({ at: 'start', fitAll: true }); // the files are the same: only the person knows
        } else expect(r.image.state.undo).toMatchObject({ at: 'start', blocked: true });
        r.image.undoByHand();
        expect(r.image.state.undo?.at).toBe('start');
        expect(r.flashed).toEqual([]);
      } finally { restore(); }
    });

    it.each(['unread', 'damaged'] as const)('the right one is %s: files that fit over USB don\'t let the other one through, and its zip brings the right one back', async (how) => {
      const { r: a, store, digest, restore } = await beside();
      try {
        const zip = await restorePointZip(RECIPE.id, (await store.getRestore(FAKE_SERIAL, `${digest}.2`))!);
        await a.image.connectAdb();
        const bad: InPlaceStore = how === 'unread' ? unreadable(store, `${digest}.2`)
          : { ...store, getRestore: async (s, d) => (await store.getRestore(s, d))?.map((f) => (d === `${digest}.2` && f.filename === 'services.jar.orig' ? { ...f, data: f.data.map((x, i) => (i === 9 ? x ^ 1 : x)) } : f)) };
        const r = rig({ dev: a.dev, store: bad });
        await r.image.startUndo();
        expect(r.image.state.undo).toEqual({ at: 'start', source: 'browser', blocked: true, onlyZip: true });
        await r.image.undoRestart();
        expect(r.image.state.undo).toMatchObject({ at: 'start', refused: expect.stringMatching(/^Pick the ZIP of the restore point/) });
        await r.image.undoFlash();
        expect(r.flashed).toEqual([]);
        await r.image.startUndo();
        await r.image.pickRestoreZip(await picked(zip), zip.name);
        expect(r.image.state.undo?.blocked).toBeUndefined();
        expect(r.image.state.undo).toMatchObject({ differ: 'place', options: [{ kind: 'original' }, { kind: 'original' }] });
        r.image.chooseRestore(r.image.state.undo!.options!.findIndex((x) => x.made !== LATER));
        await back(r);
        expect(r.image.state.undo?.at).toBe('startup');
        expect(await jar(r.dev)).toEqual(await stock());
      } finally { restore(); }
    });

    it('the one that can\'t be read holds another services.jar: over USB the files that fit settle it, as before', async () => {
      const store = memoryInPlaceStore();
      const other = await stock();
      other.fill(0x33, 100, 200);
      const digest = await sha256Hex(other);
      await store.putRestore(FAKE_SERIAL, digest, await moved(LATER, 4096 * 1000, other));
      const one = rig({ store });
      await install(one);
      const r = rig({ dev: one.dev, store: unreadable(store, digest) });
      await r.image.startUndo();
      expect(r.image.state.undo).toEqual({ at: 'start', source: 'browser', blocked: true });
      await back(r);
      expect(r.image.state.undo?.at).toBe('startup');
      expect(await jar(one.dev)).toEqual(await stock());
    });

    it('an older mark with only one that can be this run\'s goes on with it', async () => {
      const store = memoryInPlaceStore(), progress = tab();
      const a = rig({ store, progress, code: stops });
      await install(a);
      const { point: _, ...old } = progress.mark!;
      progress.mark = old;
      const r = rig({ dev: a.dev, store, progress, code: stops });
      await r.image.connectAdb();
      await r.image.restoreAfterError();
      expect(r.image.state.undo).toMatchObject({ at: 'start', source: 'browser', run: true });
      expect((await readNamedBackupZip(await picked(await r.image.restoreZip()))).files).toHaveLength(4);
    });

    it('the copy to download is this run\'s, after a reload too; without its name, none is guessed', async () => {
      const { r: a, store, progress, digest, restore } = await beside();
      try {
        const own = (await store.getRestore(FAKE_SERIAL, `${digest}.2`))!;
        const sparse = async (r: Rig) => (await readNamedBackupZip(await picked(await r.image.restoreZip()))).files.find((f) => f.filename.endsWith('.sparse'))!.data;
        const want = own.find((f) => f.filename.endsWith('.sparse'))!.data;
        expect(await sparse(a)).toEqual(want);
        expect(await sparse(rig({ dev: a.dev, store, progress }))).toEqual(want);
        const { point: _, ...old } = progress.mark!;
        progress.mark = old;
        await expect(rig({ dev: a.dev, store, progress }).image.restoreZip()).rejects.toThrow();
      } finally { restore(); }
    });

    it.each(['memory', 'IndexedDB'] as const)('an install that finds its restore point here already: the choice says when it was saved last (%s)', async (where) => {
      const idb = where === 'IndexedDB' ? installFakeIdb() : undefined;
      try {
        const store = idb ? idbInPlaceStore('test') : memoryInPlaceStore();
        const digest = await sha256Hex(await stock());
        // the Mirror's system was put back into the blocks of the first one after the second was made
        await store.putRestore(FAKE_SERIAL, digest, await moved('2020-01-01T00:00:00.000Z', 0));
        await store.putRestore(FAKE_SERIAL, digest, await moved('2020-02-01T00:00:00.000Z'));
        const one = rig({ store });
        const from = new Date().toISOString();
        await install(one);
        expect((await store.restores()).map((x) => x.digest)).toEqual([digest, `${digest}.2`]);
        const r = rig({ dev: one.dev, store });
        await r.image.startUndo();
        const made = r.image.state.undo!.options!.map((x) => x.made);
        expect(made[0]).toBe('2020-02-01T00:00:00.000Z');
        expect(made[1]! >= from).toBe(true);
        r.image.chooseRestore(1);
        await back(r, 'hand');
        expect(await jar(one.dev)).toEqual(await stock());
      } finally { idb?.restore(); }
    });

    it('a stopped install that left the boot animation alone can\'t say where it lies: another one that puts it back goes, as not compared', async () => {
      const store = memoryInPlaceStore();
      const one = rig({ store });
      await install(one);
      const two = rig({ dev: one.dev, store, deps: key('leave'), fail: (what, n) => what === 'flash system' && n === 0 });
      await toReceive(two);
      await two.image.receive();
      await two.image.connectFastboot();
      await readyRestorePoint(two);
      await saveCopy(two.image);
      await two.image.continueInstall();
      expect(two.image.state.screen).toBe('error');
      await two.image.restoreAfterError();
      expect(two.image.state.undo).toEqual({ at: 'fastboot', restarted: false, source: 'browser' });
      show(two);
      expect(text()).toContain('Kiln couldn\'t compare');
      cleanup();
      await two.image.undoFlash();
      expect(two.image.state.undo?.at).toBe('startup');
      expect(await jar(one.dev)).toEqual(await stock());
    });
  });

  it('a zip that finishes reading after another one was picked doesn\'t come back when the page is opened again', async () => {
    const one = rig();
    const { zip } = await install(one);
    const files = (await latestRestore(one.store))!.files;
    const other = await sha256Hex(new TextEncoder().encode('0000fake02'));
    const theirs = await restorePointZip(RECIPE.id, files.map((f) => (f.filename === 'manifest.json'
      ? { ...f, data: new TextEncoder().encode(JSON.stringify({ ...JSON.parse(new TextDecoder().decode(f.data)) as object, deviceIdHash: other })) } : f)));
    const r = rig({ dev: one.dev, store: memoryInPlaceStore() });
    await r.image.startUndo();
    const blob = await picked(theirs), bytes = await blob.arrayBuffer();
    let go = () => {};
    const open = new Promise<void>((x) => { go = x; });
    const reading = r.image.pickRestoreZip(Object.assign(blob, { arrayBuffer: async () => { await open; return bytes; } }), 'theirs.zip');
    await r.image.pickRestoreZip(await picked(zip), 'mine.zip');
    go();
    await reading;
    expect(r.image.state.undo).toMatchObject({ source: 'file', fileName: 'mine.zip' });
    await r.image.startUndo();
    expect(r.image.state.undo).toMatchObject({ source: 'file' });
    await back(r); // this Mirror's: with the other's, the page would refuse it by its serial
    expect(r.image.state.undo?.at).toBe('startup');
  });

  describe('a browser whose storage stops working', () => {
    /** IndexedDB that can't list its records. It answers again after many tries, so code that keeps asking fails here instead of hanging. */
    const broken = (fake: ReturnType<typeof installFakeIdb>['fake']) => {
      const asked = { times: 0 };
      fake.faults.onReadError = (_, op) => (op === 'getAll' && asked.times++ < 60 ? new DOMException('the raw browser words', 'InvalidStateError') : undefined);
      return asked;
    };

    it('the picked zip goes on without this browser\'s own, behind the same word as beside one that can\'t be read, and is written though it can\'t be kept', async () => {
      const one = rig();
      const { zip } = await install(one);
      const { fake, restore } = installFakeIdb();
      const rows = captureStats();
      try {
        const store = idbInPlaceStore('test');
        await store.restores();
        broken(fake);
        const r = rig({ dev: one.dev, store });
        await r.image.startUndo();
        expect(r.image.state.undo).toEqual({ at: 'start', error: 'the raw browser words' });
        await r.image.pickRestoreZip(await picked(zip), 'mine.zip');
        expect(r.image.state.undo).toEqual({ at: 'start', source: 'file', fileName: 'mine.zip', blocked: true, unlisted: 'the raw browser words' });
        show(r);
        expect(text()).toContain('Kiln can\'t see this browser\'s restore points');
        expect(text()).toContain('the raw browser words');
        expect(text()).not.toContain('Another restore point here can\'t be used');
        expect(button('Use buttons instead').disabled).toBe(true);
        expect(button('Restart over USB').disabled).toBe(false);
        cleanup();
        // opened again, the zip picked before still counts
        await r.image.startUndo();
        expect(r.image.state.undo).toMatchObject({ source: 'file', blocked: true, unlisted: 'the raw browser words' });
        await back(r, 'hand');
        expect(r.image.state.undo?.at).toBe('start');
        r.image.takeRisk(true);
        const asked = broken(fake);
        await back(r, 'hand');
        expect(r.image.state.undo).toMatchObject({ at: 'startup', notKept: true });
        expect(asked.times).toBeLessThan(5);
        expect(r.flashed).toEqual(['system', 'userdata']);
        expect(await jar(one.dev)).toEqual(await stock());
        r.image.confirmUndoStartup();
        await Promise.resolve();
        // the page that opened without its restore points is one stop; the zip that went on is none
        expect(rows).toEqual([expect.objectContaining({ result: 'failure', step: 'backup' }), expect.objectContaining({ result: 'success', source: 'file' })]);
      } finally { restore(); vi.unstubAllGlobals(); }
    });

    it('over USB, the picked zip goes once every file was read and fits', async () => {
      const one = rig();
      const { zip } = await install(one);
      const store: InPlaceStore = { ...memoryInPlaceStore(), restores: async () => { throw new DOMException('storage off', 'InvalidStateError'); } };
      const r = rig({ dev: one.dev, store });
      await r.image.startUndo();
      await r.image.pickRestoreZip(await picked(zip), 'mine.zip');
      await back(r);
      expect(r.image.state.undo?.at).toBe('startup');
      expect(await jar(one.dev)).toEqual(await stock());
    });

    it('stops an install with the reason before its first system write, instead of waiting forever', async () => {
      const { fake, restore } = installFakeIdb();
      try {
        const r = rig({ store: idbInPlaceStore('test') });
        await toReceive(r);
        await r.image.receive();
        const asked = broken(fake);
        await r.image.connectFastboot();
        await vi.waitFor(() => { expect(r.image.state.restorePoint?.status).toBe('error'); });
        expect(r.image.state.restorePoint?.error).toBe('the raw browser words');
        expect(asked.times).toBe(1);
        await r.image.continueInstall();
        expect(r.flashed).toEqual(['userdata']); // the stage's
      } finally { restore(); }
    });
  });

  describe('a zip that can\'t be used, picked while Kiln was still reading', () => {
    const bad = () => new NodeBlob([Uint8Array.of(1, 2, 3)]) as unknown as Blob;
    /** A zip whose bytes come only once `go` is called. */
    async function slow(zip: { blob: Blob }) {
      const blob = await picked(zip);
      const bytes = await blob.arrayBuffer();
      let go = () => {};
      const open = new Promise<void>((x) => { go = x; });
      return { blob: Object.assign(blob, { arrayBuffer: async () => { await open; return bytes; } }), go: () => { go(); } };
    }

    it('another zip: the page goes back to the restore point from before both', async () => {
      const one = rig();
      const { zip } = await install(one);
      const r = rig({ dev: one.dev, store: one.store });
      await r.image.startUndo();
      const first = await slow(zip);
      const reading = r.image.pickRestoreZip(first.blob, 'slow.zip');
      await vi.waitFor(() => { expect(r.image.state.undo?.checking).toBe(true); });
      await r.image.pickRestoreZip(bad(), 'bad.zip');
      expect(r.image.state.undo).toEqual({ at: 'start', source: 'browser', error: expect.any(String) });
      first.go();
      await reading;
      expect(r.image.state.undo?.source).toBe('browser');
      show(r);
      expect(button('Restart over USB').disabled).toBe(false);
      cleanup();
      await back(r);
      expect(r.image.state.undo?.at).toBe('startup');
    });

    it('this browser\'s own: they are read again, and the page says what was wrong with the zip', async () => {
      const one = rig();
      await install(one);
      let go = () => {};
      let asked = 0;
      const store: InPlaceStore = { ...one.store, restores: async () => { if (!asked++) await new Promise<void>((x) => { go = x; }); return one.store.restores(); } };
      const r = rig({ dev: one.dev, store });
      const rows = captureStats();
      try {
        const opening = r.image.startUndo();
        await vi.waitFor(() => { expect(asked).toBe(1); });
        await r.image.pickRestoreZip(bad(), 'bad.zip');
        go();
        await opening;
        expect(r.image.state.undo).toEqual({ at: 'start', source: 'browser', error: expect.any(String) });
        await back(r);
        expect(r.image.state.undo?.at).toBe('startup');
        r.image.confirmUndoStartup();
        await Promise.resolve();
        expect(rows).toEqual([expect.objectContaining({ result: 'failure', source: 'file' }), expect.objectContaining({ result: 'success', source: 'browser' })]);
      } finally { vi.unstubAllGlobals(); }
    });
  });

  it('a full browser stops the install before its first system write, deletes nothing, and says so', async () => {
    const one = rig();
    await install(one);
    const store: InPlaceStore = { ...one.store, putRestore: async () => { throw new DOMException('full', 'QuotaExceededError'); } };
    const two = rig({ dev: one.dev, store });
    await toReceive(two);
    await two.image.receive();
    await two.image.connectFastboot();
    await vi.waitFor(() => { expect(two.image.state.restorePoint?.status).toBe('error'); });
    render(<ImageFlow image={two.image} app={new AppSession({ frame, connect: async () => { throw new Error('not here'); } }, true)} />);
    expect(document.body.textContent).toContain('Kiln didn\'t delete any earlier restore point');
    await two.image.continueInstall();
    expect(two.flashed).toEqual(['userdata']); // the stage's
    expect(await one.store.restores()).toHaveLength(1);
  });

  describe('a second install that stops at its writes', () => {
    /** The second install, stopped at `what`, in a browser with (or without) the first restore point. */
    async function stopped(what: string, first: boolean) {
      const one = rig();
      await install(one);
      const before = await jar(one.dev);
      const two = rig({ dev: one.dev, ...(first ? { store: one.store } : {}), deps: key('other'), fail: (w, n) => (what === 'flash userdata' ? w === what && n === 1 : w === what && n === (what === 'reboot' ? 1 : 0)) });
      await toReceive(two);
      await two.image.receive();
      await two.image.connectFastboot();
      await readyRestorePoint(two);
      await saveCopy(two.image);
      await two.image.continueInstall();
      expect(two.image.state.screen).toBe('error');
      return { two, before };
    }

    it.each(['flash system', 'flash userdata', 'reboot'])('%s, with the first restore point here: the original comes back', async (what) => {
      const { two } = await stopped(what, true);
      await two.image.restoreAfterError();
      expect(two.image.state.undo).toEqual({ at: 'fastboot', source: 'browser', restarted: false, run: true });
      const r = rig({ dev: two.dev, store: two.store, progress: two.progress }); // the writes work again
      Object.assign(two.image, { d: (r.image as unknown as { d: unknown }).d });
      await two.image.undoFlash();
      expect(two.image.state.undo?.at).toBe('startup');
      expect(await jar(two.dev)).toEqual(await stock());
    });

    it.each(['flash system', 'flash userdata', 'reboot'])('%s, without it: this run\'s own goes, under its true name, also after a reload', async (what) => {
      const { two, before } = await stopped(what, false);
      await two.image.restoreAfterError();
      expect(two.image.state.undo).toEqual({ at: 'fastboot', source: 'browser', restarted: false, run: true, kind: 'changed' });
      render(<ImageFlow image={two.image} app={new AppSession({ frame, connect: async () => { throw new Error('not here'); } }, true)} />);
      expect(document.body.textContent).toContain('This won\'t bring back the original system');
      expect(document.body.textContent).not.toContain('Kiln couldn\'t compare'); // it recorded the Mirror right before that write
      // said before the steps and the button, not after them
      const page = document.querySelector('section.card')!.textContent!;
      expect(page.indexOf('This won\'t bring back')).toBeLessThan(page.indexOf('Switch the Mirror off'));
      expect(page.indexOf('I understand that this isn\'t the original')).toBeLessThan(page.indexOf('Switch the Mirror off'));
      // the write back stops too, and the page reloads: the same restore point goes on, still named for what it is
      const torn = rig({ dev: two.dev, store: two.store, progress: two.progress, fail: (w) => w === 'flash userdata' });
      Object.assign(two.image, { d: (torn.image as unknown as { d: unknown }).d });
      act(() => { two.image.understandRestore(true); });
      await act(async () => { await two.image.undoFlash(); });
      expect(two.image.state.undo).toMatchObject({ at: 'error', kind: 'changed' });
      expect(two.progress.mark).toMatchObject({ at: 'undo' });
      const again = rig({ dev: two.dev, store: two.store, progress: two.progress });
      await vi.waitFor(() => { expect(again.image.state.undo).toMatchObject({ source: 'browser', kind: 'changed' }); });
      again.image.undoByHand();
      again.image.understandRestore(true);
      await again.image.undoFlash();
      expect(again.image.state.undo).toMatchObject({ at: 'startup', kind: 'changed' });
      expect(await jar(two.dev)).toEqual(before);
    });
  });
});

describe('the way back checks everything it can before it writes', () => {
  async function installed(o: Parameters<typeof rig>[0] = {}) {
    const r = rig(o);
    await toReceive(r);
    await toRestorePoint(r);
    await r.image.continueInstall();
    await r.image.connectAdb();
    return r;
  }
  /** This browser's restore point with one file swapped for `edit`'s; the record in its manifest stays as saved. */
  async function editKept(r: Rig, edit: (files: { filename: string; data: Uint8Array }[]) => { filename: string; data: Uint8Array }[]) {
    const kept = (await latestRestore(r.store))!;
    // the store never writes over a kept restore point: this one reads back changed, as a damaged disk would give it
    const read = r.store.getRestore;
    r.store.getRestore = async (serial, digest) => (digest === kept.digest ? edit(kept.files) : read(serial, digest));
  }
  const log = (r: Rig) => r.image.state.log.join('\n');
  /** adb on the same Mirror, with services.jar as `pull` gives it (something other than Kiln changed it, say). */
  const withJar = (r: Rig, pull: () => Promise<Uint8Array>, run?: (c: string) => { out: string; code: number } | undefined) => async () => {
    const a = r.adb();
    const was = a.run.bind(a);
    return Object.assign(a, { pull, run: async (c: string, s?: AbortSignal) => run?.(c) ?? was(c, s) });
  };

  it('over adb and in fastboot: each check is in the log, and only then the writes', async () => {
    const r = await installed();
    await r.image.startUndo();
    await r.image.undoRestart();
    await r.image.undoFlash();
    expect(r.image.state.undo?.at).toBe('startup');
    const l = log(r);
    expect(l).toContain('services.jar on the Mirror is what an install wrote over the file this restore point holds');
    expect(l).toContain('bootanimation.zip on the Mirror is what an install wrote over the file this restore point holds');
    expect(l).toContain('restore point: each of its 3 files has the size and SHA-256 recorded when it was saved');
    expect(l).toContain('restore point: made on this device');
    expect(l).toMatch(/restore image: puts back the original services\.jar \(16384 bytes, SHA-256 [0-9a-f]{12}…\) in its own blocks/);
    expect(l).toContain('restore image: writes no block outside those files');
    expect(l).toContain('the Mirror\'s files were compared over adb before the restart (above), but not where they lie on the partition: adb can\'t see that');
    // the checks come before the first write
    expect(l.indexOf('restore image: writes no block outside')).toBeLessThan(l.indexOf('Writing the restore point to system'));
    expect(l).not.toContain(FAKE_SERIAL);
  });

  it('by its buttons, with no adb: says the device\'s files weren\'t checked, and checks the rest', async () => {
    const r = await installed();
    await r.image.startUndo();
    r.image.undoByHand();
    await r.image.undoFlash();
    expect(r.image.state.undo?.at).toBe('startup');
    expect(log(r)).toContain('not compared: the Mirror\'s files as they are now, and where they lie on the partition (Kiln didn\'t reach it over adb before this restart)');
    expect(log(r)).toContain('restore image: writes no block outside those files');
  });

  /** The first screen says that this restore point can't be used, the log says why, and nothing goes on with it. */
  async function unusable(r: Rig, why: RegExp) {
    const before = r.flashed.length;
    await r.image.startUndo();
    expect(r.image.state.undo).toMatchObject({ at: 'start', needs: 'first', error: expect.stringMatching(/^This restore point is damaged/) });
    expect(log(r)).toMatch(why);
    render(<ImageFlow image={r.image} app={new AppSession({ frame, connect: async () => { throw new Error('not here'); } }, true)} />);
    expect(document.body.textContent).not.toContain('Restore point found');
    expect(screen.getByRole<HTMLButtonElement>('button', { name: 'Use buttons instead' }).disabled).toBe(true);
    expect(screen.getByRole<HTMLButtonElement>('button', { name: 'Restart over USB' }).disabled).toBe(true);
    r.image.undoByHand();
    await r.image.undoFlash();
    expect(r.flashed.length).toBe(before);
    expect(r.progress.mark?.at).not.toBe('undo');
  }

  it('a file that changed since the restore point was saved: said on the first screen, before any restart', async () => {
    const r = await installed();
    await editKept(r, (files) => files.map((f) => (f.filename === 'services.jar.orig' ? { ...f, data: f.data.map((x, i) => (i === 0 ? x ^ 1 : x)) } : f)));
    await unusable(r, /services\.jar\.orig isn't the file it records/);
  });

  it('a file that changes after the first screen: nothing is written, and the screen says why with a way out', async () => {
    const r = await installed();
    await r.image.startUndo();
    r.image.undoByHand();
    const files = (r.image as unknown as { undoFiles: { files: { filename: string; data: Uint8Array }[] } }).undoFiles.files;
    const orig = files.find((f) => f.filename === 'services.jar.orig')!;
    orig.data = orig.data.map((x, i) => (i === 0 ? x ^ 1 : x));
    const before = r.flashed.length;
    await r.image.undoFlash();
    expect(r.image.state.undo?.refused).toBe('services.jar.orig isn\'t the file Kiln saved in this restore point. Nothing was written.');
    expect(r.flashed.length).toBe(before);
    expect(r.closes()).toBe(1); // the refusal lets go of fastboot: Pick another restore point connects again
    expect(r.progress.mark?.at).not.toBe('undo'); // no checkpoint: the way back didn't begin
    render(<ImageFlow image={r.image} app={new AppSession({ frame, connect: async () => { throw new Error('not here'); } }, true)} />);
    expect(screen.getByRole('heading', { name: 'Kiln won’t write this restore point' })).toBeTruthy();
    expect(screen.getByText(/services\.jar\.orig isn't the file Kiln saved/)).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Pick another restore point' })).toBeTruthy();
    await act(async () => { fireEvent.click(screen.getByRole('button', { name: 'Choose another install' })); });
    expect(r.image.state.screen).toBe('choose');
  });

  it('a restore point missing a file it recorded can\'t be used', async () => {
    const r = await installed();
    await editKept(r, (files) => files.filter((f) => f.filename !== 'services.jar.orig'));
    await unusable(r, /services\.jar\.orig is missing/);
  });

  it('a manifest the frame can\'t read can\'t be used', async () => {
    const r = await installed();
    await editKept(r, (files) => files.map((f) => {
      if (f.filename !== 'manifest.json') return f;
      const m = JSON.parse(new TextDecoder().decode(f.data)) as Record<string, unknown>;
      delete m.servicesJar;
      return { ...f, data: new TextEncoder().encode(JSON.stringify(m)) };
    }));
    await unusable(r, /The restore point's manifest doesn't describe services\.jar/);
  });

  it('a manifest that names another path is refused before anything reaches the device\'s shell', async () => {
    const r = await installed();
    await editKept(r, (files) => files.map((f) => {
      if (f.filename !== 'manifest.json') return f;
      const m = JSON.parse(new TextDecoder().decode(f.data)) as { servicesJar: Record<string, unknown> };
      m.servicesJar.path = '/nope; reboot';
      return { ...f, data: new TextEncoder().encode(JSON.stringify(m)) };
    }));
    const ran: string[] = [];
    const pulled: string[] = [];
    const b = rig({ dev: r.dev, store: r.store, progress: r.progress, deps: { requestAdb: async () => {
      const a = await withJar(r, async () => { throw new Error('No such file or directory'); }, (c) => { ran.push(c); return undefined; })();
      const pull = a.pull;
      return Object.assign(a, { pull: async (path: string, ...rest: unknown[]) => { pulled.push(path); return (pull as (...x: unknown[]) => Promise<Uint8Array>)(path, ...rest); } });
    } } });
    await b.image.startUndo();
    await b.image.undoRestart();
    expect(log(b)).toContain('The restore point\'s manifest puts services.jar somewhere other than /system/framework/services.jar.');
    expect(b.image.state.undo?.restarted).toBeUndefined();
    expect(ran.filter((c) => c.includes('nope') || c.includes('reboot'))).toEqual([]);
    expect(pulled).toEqual([]);
    expect(b.flashed).toEqual([]);
  });

  it('a restore point from before the record still goes, checked against the original file it keeps', async () => {
    const r = await installed();
    await editKept(r, (files) => files.map((f) => {
      if (f.filename !== 'manifest.json') return f;
      const m = JSON.parse(new TextDecoder().decode(f.data)) as Record<string, unknown>;
      delete m.kiln;
      return { ...f, data: new TextEncoder().encode(JSON.stringify(m)) };
    }));
    await r.image.startUndo();
    r.image.undoByHand();
    await r.image.undoFlash();
    expect(r.image.state.undo?.at).toBe('startup');
    expect(log(r)).toMatch(/made before Kiln recorded each file's SHA-256/);
  });

  it('over adb, a file something else changed since: no restart into fastboot, nothing written', async () => {
    const r = await installed();
    const b = rig({ dev: r.dev, store: r.store, progress: r.progress, deps: { requestAdb: withJar(r, async () => new Uint8Array(16384).fill(7)) } });
    await b.image.startUndo();
    await b.image.undoRestart();
    expect(b.image.state.undo).toMatchObject({ at: 'start', refused: 'services.jar on the Mirror isn\'t from any install Kiln knows here, so this restore point may not fit. If Glassworks was installed again since then, pick that install\'s ZIP too: Kiln then recognizes the file and still restores the system from before. Nothing was changed.' });
    expect(b.image.state.undo?.restarted).toBeUndefined();
    expect(b.flashed).toEqual([]);
  });

  it('over adb, a file that\'s gone is refused; one Kiln can\'t read is logged as unchecked, and the restore goes on', async () => {
    const r = await installed();
    const gone = rig({ dev: r.dev, store: r.store, progress: r.progress, deps: { requestAdb: withJar(r, async () => { throw new Error('No such file or directory'); },
      (c) => (c.startsWith('ls ') ? { out: `ls: ${c.slice(3)}: No such file or directory\n`, code: 1 } : undefined)) } });
    await gone.image.startUndo();
    await gone.image.undoRestart();
    expect(gone.image.state.undo?.refused).toMatch(/^services\.jar is no longer on the Mirror, so this restore point doesn't fit its system anymore\. Nothing was changed\.$/);
    const unread = rig({ dev: r.dev, store: r.store, progress: r.progress, deps: { requestAdb: withJar(r, async () => { throw new Error('Permission denied'); }) } });
    await unread.image.startUndo();
    await unread.image.undoRestart();
    expect(unread.image.state.undo).toMatchObject({ at: 'fastboot', restarted: true });
    expect(log(unread)).toContain('not checked: services.jar (Kiln couldn\'t read it: Permission denied)');
    await unread.image.undoFlash();
    expect(unread.image.state.undo?.at).toBe('startup');
    expect(log(unread)).toContain('not compared: the Mirror\'s files as they are now');
    expect(unread.image.state.undo?.compared).toBe(false);
  });

  it('after a write the system didn\'t take, the original file is what the restore expects too', async () => {
    const r = rig({ systemNotTaken: true });
    await toReceive(r);
    await toRestorePoint(r);
    await r.image.continueInstall();
    await r.image.connectAdb();
    expect(r.image.state.notTaken).toBe(true);
    await r.image.restoreAfterError();
    await vi.waitFor(() => expect(r.image.state.undo?.source).toBe('browser'));
    await r.image.undoRestart();
    expect(log(r)).toContain('services.jar on the Mirror is the file this restore point holds: the restore writes the same bytes back');
    await r.image.undoFlash();
    expect(r.image.state.undo?.at).toBe('startup');
  });
});

describe('the app\'s install after a reload', () => {
  it('keeps the APK picker, and Connect shut, until an APK passes its checks', async () => {
    const progress = tab();
    progress.mark = { at: 'flashed', image: RECIPE.id };
    const r = rig({ progress });
    expect(r.image.state).toMatchObject({ screen: 'adb', round: 2 });
    const app = new AppSession({ frame, connect: async () => { throw new Error('not here'); } }, true);
    await app.pickApk('not-an-apk.apk', new Uint8Array([1, 2, 3]));
    expect(app.state.apk?.error).toBeTruthy();
    render(<ImageFlow image={r.image} app={app} />);
    // the resume screen first, with the restore point beside Continue
    expect(screen.getByRole('heading', { name: 'Pick up where you left off' })).toBeTruthy();
    expect(screen.getAllByRole('button', { name: 'Restore the original system' }).length).toBeGreaterThan(0);
    fireEvent.click(screen.getByRole('button', { name: 'Continue' }));
    const picker = () => document.querySelector('input[type=file][accept*=".apk"]');
    expect(picker()).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Connect' }).hasAttribute('disabled')).toBe(true);
    await act(async () => { await app.pickApk('glassworks.apk', mirrorEntry.sim.apk()); });
    expect(picker()).toBeNull();
    expect(screen.getByRole('button', { name: 'Connect' }).hasAttribute('disabled')).toBe(false);
  });
});

describe('a stop in the second fastboot session', () => {
  async function stopped(fail: (what: string, n: number) => boolean) {
    const r = rig({ fail });
    await toReceive(r);
    await toRestorePoint(r);
    await r.image.continueInstall();
    expect(r.image.state.screen).toBe('error');
    return r;
  }

  it('Try again writes the system again when its write failed, rather than skipping to userdata', async () => {
    const r = await stopped((what, n) => what === 'flash system' && n === 0);
    expect(r.flashed).toEqual(['userdata']);
    expect(r.image.tryAgainLands()).toBe('fastboot');
    r.image.tryAgain();
    await r.image.connectFastboot();
    await vi.waitFor(() => expect(r.image.state.screen).toBe('adb'));
    expect(r.flashed).toEqual(['userdata', 'system', 'userdata']);
  });

  it('a restart that failed is tried again on the same round, with nothing staged or written again', async () => {
    const r = await stopped((what, n) => what === 'reboot' && n === 1); // the stage's restart is n 0
    expect(r.flashed).toEqual(['userdata', 'system', 'userdata']);
    expect(r.image.tryAgainLands()).toBe('fastboot');
    r.image.tryAgain();
    expect(r.image.state).toMatchObject({ screen: 'fastboot', round: 2 });
    await r.image.connectFastboot();
    await vi.waitFor(() => expect(r.image.state.screen).toBe('adb'));
    expect(r.flashed).toEqual(['userdata', 'system', 'userdata']);
  });

  it('offers the restore point from the error once it is saved, and writes it with a fresh userdata', async () => {
    const r = await stopped((what, n) => what === 'flash userdata' && n === 1);
    render(<ImageFlow image={r.image} app={new AppSession({ frame, connect: async () => { throw new Error('not here'); } }, true)} />);
    fireEvent.click(screen.getByRole('button', { name: 'Restore the original system' }));
    await vi.waitFor(() => { expect(r.image.state).toMatchObject({ screen: 'undo', undo: { at: 'fastboot', source: 'browser' } }); });
    await act(async () => { await r.image.undoFlash(); });
    expect(r.image.state.undo?.at).toBe('startup');
    expect(r.flashed).toEqual(['userdata', 'system', 'system', 'userdata']);
  });
});

describe('the app\'s install on the device it wrote', () => {
  it('turns away another device that trusts this browser, and stays on the step to connect the right one', async () => {
    const r = rig();
    await toReceive(r);
    await toRestorePoint(r);
    await r.image.continueInstall();
    expect(r.progress.mark).toMatchObject({ at: 'flashed', serial: FAKE_SERIAL });
    const other = () => { const a = r.adb(); const run = a.run.bind(a); return Object.assign(a, { run: async (c: string) => (c === 'getprop ro.serialno' ? { out: '0000fake02\n', code: 0 } : run(c)) }); };
    // after a reload, on the mark
    const b = rig({ dev: r.dev, store: r.store, progress: r.progress, deps: { requestAdb: async () => other() } });
    expect(b.image.state.screen).toBe('adb');
    await b.image.connectAdb();
    expect(b.image.state).toMatchObject({ screen: 'adb', connectError: expect.stringMatching(/isn't the device Kiln updated/) });
    expect((r.dev.adb() as unknown as { installed?: number }).installed).toBeUndefined();
    await r.image.connectAdb();
    expect(r.image.state.firstBoot).toBeTruthy();
  });

  it('a stop in the app\'s install still opens the way back, on the restore point this browser saved', async () => {
    const r = rig({ code: { appInstall: async () => { throw new Error('pm install failed'); } } });
    await toReceive(r);
    await toRestorePoint(r);
    await r.image.continueInstall();
    await r.image.connectAdb();
    expect(r.image.state).toMatchObject({ screen: 'error', work: { step: 'app-install' } });
    render(<ImageFlow image={r.image} app={new AppSession({ frame, connect: async () => { throw new Error('not here'); } }, true)} />);
    await act(async () => { fireEvent.click(screen.getByRole('button', { name: 'Restore the original system' })); });
    await vi.waitFor(() => expect(r.image.state).toMatchObject({ screen: 'undo', undo: { at: 'start', source: 'browser' } }));
  });
});

describe('the way back after the review\'s second round', () => {
  it('a stop in the app\'s install after a reload opens this run\'s restore point, never a newer one of another device', async () => {
    const dev = sim.device({});
    const store = memoryInPlaceStore();
    const progress = tab();
    const a = rig({ dev, store, progress });
    await toReceive(a);
    await toRestorePoint(a);
    await a.image.continueInstall();
    expect(progress.mark).toMatchObject({ at: 'flashed', serial: FAKE_SERIAL, digest: expect.any(String) });
    const own = (await latestRestore(store))!;
    // another Mirror's restore point, kept in this browser after this one
    await store.putRestore('0000fake02', 'other', own.files.map((f) => (f.filename === 'manifest.json' ? { ...f, data: new TextEncoder().encode('{"deviceIdHash":"' + '1'.repeat(64) + '"}') } : f)));
    const b = rig({ dev, store, progress, code: { appInstall: async () => { throw new Error('pm install failed'); } } });
    await b.image.connectAdb();
    expect(b.image.state).toMatchObject({ screen: 'error', work: { step: 'app-install' } });
    render(<ImageFlow image={b.image} app={new AppSession({ frame, connect: async () => { throw new Error('not here'); } }, true)} />);
    await act(async () => { fireEvent.click(screen.getByRole('button', { name: 'Restore the original system' })); });
    await vi.waitFor(() => expect(b.image.state).toMatchObject({ screen: 'undo', undo: { at: 'start', source: 'browser' } }));
    await b.image.undoRestart();
    await b.image.undoFlash();
    expect(b.image.state.undo?.at).toBe('startup'); // this Mirror's own: the other one would have been refused
  });

  it('a way back from a picked zip that stops goes on with that zip after a reload, and only on the device it began', async () => {
    const { r, zip } = await (async () => {
      const x = rig();
      await toReceive(x);
      await toRestorePoint(x);
      const z = await saveCopy(x.image);
      await x.image.continueInstall();
      await x.image.connectAdb();
      return { r: x, zip: z };
    })();
    const store = memoryInPlaceStore(); // a browser that kept nothing
    const progress = tab();
    const a = rig({ dev: r.dev, store, progress, fail: (what) => what === 'flash userdata' });
    await a.image.startUndo();
    await a.image.pickRestoreZip(new NodeBlob([await bytesOf(zip.blob) as Uint8Array<ArrayBuffer>]) as unknown as Blob, zip.name);
    a.image.undoByHand();
    await a.image.undoFlash();
    expect(a.flashed).toEqual(['system']);
    expect(progress.mark).toMatchObject({ at: 'undo', serial: FAKE_SERIAL, restore: expect.any(Object) });
    const b = rig({ dev: r.dev, store, progress });
    await vi.waitFor(() => expect(b.image.state).toMatchObject({ screen: 'undo', undo: { source: 'browser' } }));
    const c = rig({ dev: r.dev, store, progress: Object.assign(tab(), { mark: { ...progress.mark!, serial: '0000fake02' } }) });
    await vi.waitFor(() => expect(c.image.state.undo?.source).toBe('browser'));
    c.image.undoByHand();
    await c.image.undoFlash();
    expect(c.flashed).toEqual(['system', 'userdata']);
    b.image.undoByHand();
    await b.image.undoFlash();
    expect(b.image.state.undo?.at).toBe('startup');
    expect(b.flashed).toEqual(['system', 'userdata']);
  });
});

describe('checkpoints before a restart or a write', () => {
  it('the stage, once written, resumes on receive after a reload, even when its restart didn\'t happen', async () => {
    const dev = sim.device({});
    const progress = tab();
    const a = rig({ dev, progress, fail: (what, n) => what === 'reboot' && n === 0 });
    a.image.pick(RECIPE.id);
    a.image.choose();
    a.image.toFastboot();
    await a.image.connectFastboot();
    a.image.understand(true);
    await a.image.flash();
    expect(a.image.state.screen).toBe('error');
    expect(progress.mark).toMatchObject({ at: 'staged', serial: FAKE_SERIAL, secret: expect.any(String) });
    const b = rig({ dev, progress });
    expect(b.image.state).toMatchObject({ screen: 'receive', round: 1 });
  });

  it('a system write that stopped partway counts: a lost bundle then offers the way back, not a new install', async () => {
    const dev = sim.device({});
    const store = memoryInPlaceStore();
    const progress = tab();
    const a = rig({ dev, store, progress, fail: (what, n) => what === 'flash system' && n === 0 });
    await toReceive(a);
    await toRestorePoint(a);
    await a.image.continueInstall();
    expect(progress.mark).toMatchObject({ at: 'received', wrote: [], began: ['system-in-place'] });
    const b = rig({ dev, progress, store: Object.assign(memoryInPlaceStore(), { getRestore: store.getRestore }) });
    await b.image.connectFastboot();
    await vi.waitFor(() => expect(b.image.state.screen).toBe('error'));
    expect(b.image.state.bundleLost).toBe('restore');
  });
});

describe('a bundle this browser no longer has', () => {
  it('a file from this run\'s agent is taken after a Bluetooth attempt that read another description', async () => {
    const secret = new Uint8Array(32).fill(5);
    const r = rig({ dev: sim.device({ lan: 'offline', bleFrameDelayMs: 40 }), deps: { secret: () => secret } });
    await toReceive(r);
    const p = r.image.receive();
    await vi.waitFor(() => expect(r.image.state.receive?.pageUrl).toBeTruthy());
    await r.image.cancelReceive();
    await p;
    const other = await buildFakeGwsbBundle({ secret, jarBytes: new Uint8Array(16384).fill(4) });
    await r.image.receiveFile(new NodeBlob([other.bytes as Uint8Array<ArrayBuffer>]) as unknown as Blob);
    expect(r.image.state.receive?.error ?? null).toBeNull();
    expect(r.image.state).toMatchObject({ screen: 'fastboot', round: 2 });
  }, 20_000);

  it('with nothing of the second session written: Try again starts the install over from its first screen', async () => {
    const dev = sim.device({});
    const progress = tab();
    const a = rig({ dev, progress });
    await toReceive(a);
    await a.image.receive();
    // the page reloads in a browser that dropped the bundle
    const b = rig({ dev, progress, store: memoryInPlaceStore() });
    await b.image.connectFastboot();
    await vi.waitFor(() => expect(b.image.state.screen).toBe('error'));
    expect(b.image.state).toMatchObject({ bundleLost: 'restart', error: expect.stringMatching(/no longer has the bundle/) });
    expect(b.image.tryAgainLands()).toBe('image');
    b.image.tryAgain();
    expect(b.image.state).toMatchObject({ screen: 'image', bundleLost: undefined });
    expect(b.flashed).toEqual([]);
  });

  it('after a write, or a kept copy that isn\'t the one the writes came from: the way back, never staging again', async () => {
    const dev = sim.device({});
    const store = memoryInPlaceStore();
    const progress = tab();
    const a = rig({ dev, store, progress, fail: (what, n) => what === 'flash userdata' && n === 1 });
    await toReceive(a);
    await toRestorePoint(a);
    await a.image.continueInstall();
    expect(progress.mark).toMatchObject({ at: 'received', wrote: ['system-in-place'], bundle: expect.stringMatching(/^[0-9a-f]{64}$/) });
    progress.mark = { ...progress.mark!, bundle: '0'.repeat(64) }; // the same file's digest, another whole bundle
    const b = rig({ dev, store, progress });
    await b.image.connectFastboot();
    await vi.waitFor(() => expect(b.image.state.screen).toBe('error'));
    expect(b.image.state).toMatchObject({ bundleLost: 'restore', error: expect.stringMatching(/isn't the one this install wrote from/) });
    expect(b.flashed).toEqual([]);
    render(<ImageFlow image={b.image} app={new AppSession({ frame, connect: async () => { throw new Error('not here'); } }, true)} />);
    expect(screen.queryByRole('button', { name: 'Try again' })).toBeNull();
    await act(async () => { fireEvent.click(screen.getByRole('button', { name: 'Restore the original system' })); });
    await vi.waitFor(() => expect(b.image.state).toMatchObject({ screen: 'undo', undo: { at: 'fastboot', source: 'browser' } }));
  });
});

describe('the system write, read back after the restart', () => {
  async function toAppInstall(o: Parameters<typeof rig>[0] = {}) {
    const r = rig(o);
    await toReceive(r);
    await toRestorePoint(r);
    await r.image.continueInstall();
    expect(r.image.state.screen).toBe('adb');
    return r;
  }
  const installed = (r: Rig) => (r.dev.adb() as unknown as { installed?: number }).installed;

  it('keeps what to read back in the tab\'s mark: paths and hashes, from the frame\'s build', async () => {
    const r = await toAppInstall();
    expect(r.progress.mark).toMatchObject({ at: 'flashed', readBack: ['/system/framework/services.jar', '/system/media/bootanimation.zip'].map((path) => ({ path, sha256: expect.stringMatching(/^[0-9a-f]{64}$/) })) });
  });

  it('a file that isn\'t what Kiln wrote stops before the app\'s install, with the way back as its one action', async () => {
    const r = await toAppInstall({ systemNotTaken: true });
    await r.image.connectAdb();
    expect(r.image.state).toMatchObject({ screen: 'error', notTaken: true, work: { step: 'app-install' } });
    expect(r.image.state.error).toMatch(/services\.jar on the Mirror isn't what Kiln wrote \(SHA-256 [0-9a-f]{12}…, expected [0-9a-f]{12}…\)\. Nothing was installed\./);
    expect(installed(r)).toBeUndefined();
    expect(r.image.state.log.join('\n')).not.toContain('Installing');
    render(<ImageFlow image={r.image} app={new AppSession({ frame, connect: async () => { throw new Error('not here'); } }, true)} />);
    expect(screen.queryByRole('button', { name: 'Try again' })).toBeNull();
    const back = screen.getByRole('button', { name: 'Restore the original system' });
    expect(back.className).toContain('ember');
    await act(async () => { fireEvent.click(back); });
    await vi.waitFor(() => expect(r.image.state).toMatchObject({ screen: 'undo', undo: { at: 'start', source: 'browser' } }));
  });

  it('a file Kiln can\'t read is said plainly in the log, and the install goes on', async () => {
    const r = await toAppInstall({ unreadable: true });
    await r.image.connectAdb();
    expect(r.image.state.firstBoot).toBeTruthy();
    const log = r.image.state.log.join('\n');
    expect(log).toContain('Not read back: services.jar');
    expect(log).toMatch(/couldn't read \/system\/framework\/services\.jar back from the Mirror \(.*Permission denied\), so this write is unchecked/);
  });

  it('a reload that resumes on the app\'s install still reads back, from the mark', async () => {
    const r = await toAppInstall();
    const b = rig({ dev: r.dev, store: r.store, progress: r.progress });
    expect(b.image.state.screen).toBe('adb');
    await b.image.connectAdb();
    expect(b.image.state.firstBoot).toBeTruthy();
    expect(b.image.state.log.join('\n')).toContain('services.jar on the Mirror matches what Kiln wrote');
  });

  it('a reload after a write that didn\'t take still stops there', async () => {
    const r = await toAppInstall({ systemNotTaken: true });
    const b = rig({ dev: r.dev, store: r.store, progress: r.progress });
    await b.image.connectAdb();
    expect(b.image.state).toMatchObject({ screen: 'error', notTaken: true });
    expect(installed(r)).toBeUndefined();
  });

  it('a mark from before the read back says it can\'t check, and goes on', async () => {
    const r = await toAppInstall();
    const { readBack: _, ...old } = r.progress.mark!;
    r.progress.mark = old;
    const b = rig({ dev: r.dev, store: r.store, progress: r.progress });
    await b.image.connectAdb();
    expect(b.image.state.firstBoot).toBeTruthy();
    expect(b.image.state.log.join('\n')).toContain('no record of which files the install changed');
  });

  it('the simulated Mirror\'s file follows the writes: Kiln\'s, then the way back\'s stock one', async () => {
    const r = await toAppInstall();
    const jar = () => r.dev.adb().pull!('/system/framework/services.jar').then(sha256Hex);
    const stock = await sha256Hex((await buildFakeGwsbBundle()).jarBytes);
    expect(await jar()).toBe(r.progress.mark?.readBack?.[0]?.sha256);
    expect(await jar()).not.toBe(stock);
    await r.image.startUndo();
    await r.image.undoRestart();
    await r.image.undoFlash();
    expect(r.image.state.undo?.at).toBe('startup');
    expect(await jar()).toBe(stock);
  });
});

describe('routes and screens', () => {
  it('each screen is on its step\'s route, and undo has its own', () => {
    const routes = installRoutes(mirrorFrame.id);
    expect(routes.inPlace).toEqual({ stock: 'stock', 'stock-fastboot': 'stock/fastboot', stage: 'stock/stage', receive: 'stock/receive', install: 'stock/install', 'first-start': 'stock/first-start' });
    expect(routes.image).toMatchObject({ image: '', fastboot: 'fastboot' });
    const ids = Object.keys(routes.inPlace);
    const at = (s: Partial<ImageSession['state']>) => inPlaceStep({ screen: 'choose', picked: '', open: false, link: false, files: [], wifi: { ssid: '', password: '' }, understood: false, log: [], ...s }, ids);
    expect(at({ screen: 'image' })).toBe('stock');
    expect(at({ screen: 'fastboot', round: 1 })).toBe('stock-fastboot');
    expect(at({ screen: 'working', round: 1, work: { step: 'stage', x: 0 } })).toBe('stage');
    expect(at({ screen: 'receive', round: 1 })).toBe('receive');
    expect(at({ screen: 'restore-point', round: 2 })).toBe('install');
    expect(at({ screen: 'adb', round: 2 })).toBe('first-start');
    // a kept session back on the choice after the app's install connected: the choice's route, not the install's
    expect(at({ screen: 'choose', round: 2, work: { step: 'app-install', x: 1 } })).toBe('stock');
    expect(Object.keys(routesOf(mirrorFrame.id))).toEqual(expect.arrayContaining(['undo', 'undo/connect', 'undo/restore', 'undo/done']));
  });

  it.each(['place-start', 'place-fastboot', 'place-confirm', 'place-receive-file', 'place-restore-point', 'place-restore-offered', 'place-restore-copied', 'place-fastboot-again', 'place-connect', 'place-first-start', 'place-installing',
    'place-error-write', 'place-undo', 'place-undo-fastboot', 'place-undo-working', 'place-undo-error', 'place-undo-done', 'place-undo-refused', 'place-error-bundle', 'place-error-lost', 'place-error-not-taken'] as const)('%s renders, with one ember button at most', async (d) => {
    const h = handTo();
    const { image, app } = await imageDemo(mirrorEntry, d, true, {}, h.handOver);
    render(<ImageFlow image={image} app={app} />);
    await act(async () => {});
    expect(document.querySelectorAll('.btn.ember').length).toBeLessThanOrEqual(1);
    expect(document.body.textContent).not.toContain(FAKE_SERIAL);
    expect(document.body.textContent).not.toContain('Check every part'); // the restore isn't read back, so no screen says it is
  }, 20_000);

  it.each(['place-undo-startup', 'place-undo-restart-error'] as const)('%s waits for the owner to confirm startup', async (name) => {
    const { image, app } = await imageDemo(mirrorEntry, name, true);
    render(<ImageFlow image={image} app={app} />);
    const failed = name === 'place-undo-restart-error';
    expect(screen.getByRole('heading', { name: failed ? 'Restart unconfirmed' : 'Check the start screen' })).toBeTruthy();
    expect(screen.queryByRole('button', { name: 'Try again' }) !== null).toBe(failed);
    expect(document.body.textContent).toContain('The Mirror accepted everything Kiln wrote.');
    expect(document.body.textContent).not.toContain('The restore stopped');
    expect(screen.queryByText('Startup confirmed')).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: 'I see the original start screen' }));
    expect(image.state.undo?.at).toBe('done');
    expect(screen.getByRole('heading', { name: 'Startup confirmed' })).toBeTruthy();
    expect(image.state.log.join('\n')).toContain('owner confirmed the original start screen');
  });

  it('place-undo-refused stops on the refusal, with nothing written and the way out', async () => {
    const { image, app } = await imageDemo(mirrorEntry, 'place-undo-refused', true);
    expect(image.state.undo?.refused).toMatch(/isn't from any install Kiln knows here.*Nothing was changed\./);
    render(<ImageFlow image={image} app={app} />);
    await act(async () => {});
    expect(screen.getByRole('heading', { name: 'Kiln won’t write this restore point' })).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Choose another install' }).className).toContain('ember');
  });

  it('the first screen says the whole road up front: every part, in order, the person\'s marked, with how long', async () => {
    const { image, app } = await imageDemo(mirrorEntry, 'place-start', true);
    render(<ImageFlow image={image} app={app} />);
    const road = [...document.querySelectorAll('.road-list li')].map((li) => {
      const time = li.querySelector('.road-time')?.textContent;
      // the person's rows carry the marker and, when there is one, the estimate too
      expect(!!li.querySelector('.road-you')).toBe(li.classList.contains('you'));
      return `${li.classList.contains('you') ? 'You: ' : ''}${li.querySelector('.road-t')!.textContent}${time ? ` (${time})` : ''}`;
    });
    expect(road).toEqual([
      'You: Put the Mirror in fastboot mode (about 10 minutes)',
      'Kiln adds a small setup helper. The original system isn’t touched',
      'You: Join the Mirror’s own Wi-Fi, so Kiln can copy the parts of its system it will change (5–7 minutes)',
      'You: Fastboot mode once more',
      'Kiln prepares the changes and checks them',
      'You: Kiln saves a restore point, and you download a copy',
      'Kiln writes the changes',
      'It starts for the first time, and Kiln installs Glassworks (4–5 minutes)',
      'You: Set it up: Wi-Fi, Home Assistant and panes',
    ]);
    expect(document.querySelector('.road-h')!.textContent).toBe('What happens · 20–30 minutes');
  });

  it('the in-place screens say no plumbing: no bundle, no agent, no SHA-256, no sparse', async () => {
    for (const d of ['place-start', 'place-fastboot', 'place-confirm', 'place-join-wifi', 'place-joined', 'place-receive-ble', 'place-receive-lan', 'place-wifi-unreachable', 'place-lna-denied',
      'place-receive-file', 'place-error-bundle', 'place-fastboot-again', 'place-restore-point', 'place-working', 'place-connect', 'place-first-start', 'place-resume', 'place-resume-staged',
      'place-undo', 'place-undo-fastboot'] as const) {
      const { image, app } = await imageDemo(mirrorEntry, d, true);
      render(<ImageFlow image={image} app={app} />);
      await act(async () => {});
      // what a person reads: the page without its technical log, which is for help
      const main = document.querySelector('main')!.cloneNode(true) as HTMLElement;
      main.querySelectorAll('.details').forEach((x) => x.remove());
      const rail = document.querySelector('.rail')!.textContent ?? '';
      expect(`${main.textContent} ${rail}`, d).not.toMatch(/bundle|agent|SHA-256|sparse|Refract/i);
      cleanup();
    }
  }, 60_000);

  it('the wait for the first start has its own row after the restart, and the list never goes back', async () => {
    const h = handTo();
    const { image, app } = await imageDemo(mirrorEntry, 'place-working', true, {}, h.handOver);
    render(<ImageFlow image={image} app={app} />);
    const cur = () => document.querySelector('.prow.now .plabel')?.textContent;
    const done = () => [...document.querySelectorAll('.prow.done .plabel')].map((x) => x.textContent);
    await act(async () => { (image as unknown as { set(p: object): void }).set({ screen: 'working', round: 2, work: { step: 'restart', x: 0 } }); });
    expect(cur()).toBe('Restart the Mirror');
    await act(async () => { (image as unknown as { set(p: object): void }).set({ work: { step: 'first-boot', x: 0 } }); });
    expect(cur()).toBe('Let it finish its first start');
    expect(done()).toEqual(['Prepare the changes and check them', 'Write the new system', 'Start its app storage fresh', 'Restart the Mirror', 'Connect to the Mirror']);
    expect(screen.getByText('Usually 4–5 minutes')).toBeTruthy();
    await act(async () => { (image as unknown as { set(p: object): void }).set({ work: { step: 'app-install', x: 0 } }); });
    expect(cur()).toBe('Install Glassworks and hide the original apps');
    // a step reported late never pulls the list back
    await act(async () => { (image as unknown as { set(p: object): void }).set({ work: { step: 'in-place', x: 0 } }); });
    expect(cur()).toBe('Install Glassworks and hide the original apps');
  }, 20_000);

  it('the way back has its own rail, not the install\'s', () => {
    const at = (undo: { at: 'start' | 'fastboot' | 'working' | 'error' | 'startup' | 'restart-error' | 'done' }) =>
      imageRail({ screen: 'undo', undo, picked: RECIPE.id, files: [], wifi: { ssid: '', password: '' }, understood: false, log: [] } as never, mirrorFrame, false, true);
    expect(at({ at: 'start' }).map((x) => x.name)).toEqual(['Restore point', 'Fastboot', 'Restore', 'Done']);
    expect(at({ at: 'working' }).map((x) => x.mark)).toEqual(['done', 'done', 'now', 'todo']);
    expect(at({ at: 'error' })[2]!.mark).toBe('bad');
    expect(at({ at: 'startup' }).map((x) => x.mark)).toEqual(['done', 'done', 'done', 'now']);
    expect(at({ at: 'restart-error' }).map((x) => x.mark)).toEqual(['done', 'done', 'done', 'bad']);
    expect(at({ at: 'done' }).every((x) => x.mark === 'done')).toBe(true);
  });

  it('place-error-lost stops on the lost bundle after a write, with the way back as its one action', async () => {
    const { image, app } = await imageDemo(mirrorEntry, 'place-error-lost', true, {}, handTo().handOver);
    expect(image.state).toMatchObject({ screen: 'error', bundleLost: 'restore' });
    render(<ImageFlow image={image} app={app} />);
    expect(screen.getByRole('button', { name: 'Restore the original system' }).className).toContain('ember');
    expect(screen.queryByRole('button', { name: 'Try again' })).toBeNull();
  }, 20_000);

  it('the restore point\'s Continue opens once it is saved and checked, and the person confirms a copy is on the computer', async () => {
    const h = handTo();
    const { image, app } = await imageDemo(mirrorEntry, 'place-restore-point', true, {}, h.handOver);
    render(<ImageFlow image={image} app={app} />);
    expect(screen.getByText(/Saved in this browser/)).toBeTruthy();
    const go = () => screen.getByRole('button', { name: 'Continue' });
    expect(go().hasAttribute('disabled')).toBe(true);
    // why, in one line beside it
    expect(go().getAttribute('aria-describedby')).toBe('continue-why');
    expect(document.getElementById('continue-why')!.textContent).toBe('Continue opens once a copy is on this computer.');
    await act(async () => { fireEvent.click(screen.getByRole('button', { name: 'Download a copy' })); });
    // the browser can't say the download landed: Continue waits for the person to say it's saved
    const saved = await vi.waitFor(() => screen.getByRole('checkbox', { name: 'I saved the ZIP on this computer' }));
    expect(go().hasAttribute('disabled')).toBe(true);
    expect(document.getElementById('continue-why')!.textContent).toBe('Continue opens once you confirm the copy is saved.');
    expect(screen.getByRole('button', { name: 'Download again' })).toBeTruthy();
    await act(async () => { fireEvent.click(saved); });
    await vi.waitFor(() => expect(go().hasAttribute('disabled')).toBe(false));
    expect(go().className).toContain('ember');
    expect(document.getElementById('continue-why')).toBeNull();
    expect(screen.getByText('A copy is on this computer')).toBeTruthy();
  });
});

function bytesOf(b: Blob): Promise<Uint8Array> {
  if (typeof b.arrayBuffer === 'function') return b.arrayBuffer().then((x) => new Uint8Array(x));
  return new Promise((resolve, reject) => {
    const r = new FileReader();
    r.onload = () => resolve(new Uint8Array(r.result as ArrayBuffer));
    r.onerror = () => reject(r.error);
    r.readAsArrayBuffer(b);
  });
}

