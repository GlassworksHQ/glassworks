// @vitest-environment jsdom
// The first start is through: the page must not show the install's first screen while Kiln reads the version for the
// anonymous count. The standard flow takes the device in the same step the install screens end.
import { SYSTEM_BYTES, USERDATA_BYTES, type FastbootLike } from '@glassworks/lululemon-mirror-installer';
import { FirstBootMirror, fakeMirrorApk } from '@glassworks/lululemon-mirror-installer/fakes';
import type { PanelShell } from '@glassworks/adb';
import { afterEach, expect, it, vi } from 'vitest';
import { ImageSession, type ImageMaker } from '../src/device/imageSession';
import { AppSession } from '../src/device/appSession';
import { mirrorFrame } from './mirror-frame';

afterEach(() => { vi.unstubAllGlobals(); localStorage.clear(); });

type Run = FirstBootMirror['run'];

/** A whole install up to the first start, on a Mirror whose version read (`getprop ro.build.…`) goes through `read`. */
async function firstStart(read: (run: Run, cmd: string) => ReturnType<Run>) {
  vi.stubGlobal('location', { origin: 'https://kiln.glassworks.dev', search: '', pathname: '/lululemon-mirror' });
  const fetch = vi.fn(async (_url: string, _init?: RequestInit) => new Response(null, { status: 204 }));
  vi.stubGlobal('fetch', fetch);
  const images = {
    async fetch(_: unknown, p: (x: number) => void) { p(1); }, async download() {}, async file(n: string) { return new Blob([n]); }, async check() {},
    async wifi() { throw new Error('unused'); }, async adbKey() { throw new Error('unused'); }, async systemKey() { throw new Error('unused'); },
    async build() { return { system: new Blob(['SS']), userdata: new Blob(['U']) }; }, async discard() {},
  } as unknown as ImageMaker;
  const fb: FastbootLike = {
    async getvar(n) { if (n === 'max-download-size') return '0x10000000'; throw new Error('FAIL'); },
    async partitionSize(n) { return n === 'system' ? SYSTEM_BYTES : USERDATA_BYTES; },
    async flashBlob(_, __, p = () => {}) { p(1); }, async reboot() {},
  };
  const mirror = new FirstBootMirror();
  const run = mirror.run.bind(mirror);
  mirror.run = (cmd: string) => (/^getprop (ro\.build\.(id|display)|ro\.product\.version|vendor\.)/.test(cmd) ? read(run, cmd) : run(cmd));
  const app = new AppSession({ frame: mirrorFrame, connect: async () => { throw new Error('unused'); } }, true);
  const handed: PanelShell[] = [];
  const f = new ImageSession({
    frame: mirrorFrame, images, refract: 'https://proxy.test', requestFastboot: async () => fb, requestAdb: async () => mirror,
    adbKey: () => 'QAAA= kiln@glassworks', apk: () => app.apkBytes(), sleep: async () => {}, handOver: (p) => { handed.push(p); },
  });
  f.pick(mirrorFrame.imageFlow.recipes[0]!.id);
  f.choose();
  await f.download();
  await app.pickApk('kiosk.apk', fakeMirrorApk());
  f.toFastboot(); await f.connectFastboot(); f.understand(true); await f.flash();
  expect(f.state.screen).toBe('adb');

  const counted = () => fetch.mock.calls.filter(([url]) => String(url).endsWith('/kiln-stats')).map(([, init]) => JSON.parse(String(init!.body)) as Record<string, unknown>);
  return { f, mirror, handed, counted };
}

it('hands the device over before the install screens go back to the start, however slow the version read is', async () => {
  // the Mirror is still busy with its first start: this property takes a while
  const { f, mirror, handed } = await firstStart(async (run, cmd) => { await new Promise((r) => setTimeout(r, 100)); return run(cmd); });
  const strayed: string[] = [];
  const done = f.connectAdb();
  const watch = setInterval(() => { if (f.state.screen !== 'working' && f.state.screen !== 'adb' && !handed.length) strayed.push(f.state.screen); }, 5);
  await done;
  clearInterval(watch);
  expect(f.state.error).toBeUndefined();
  expect(handed).toEqual([mirror]);
  expect(strayed).toEqual([]);
});

// The count is never worth a finished install: whatever the read does, the hand-over follows within a few seconds.
it.each<[string, () => ReturnType<Run>]>([
  ['fails', () => Promise.reject(new Error('transferIn: the device was disconnected'))],
  ['throws at once', () => { throw new Error('the connection is closed'); }],
  ['answers nothing Kiln knows', async () => ({}) as Awaited<ReturnType<Run>>],
  ['never answers, not even to its deadline', () => new Promise(() => {})],
])('a version read that %s neither stops nor holds up a finished install', async (_, read) => {
  const { f, mirror, handed } = await firstStart(read);
  const before = performance.now();
  await f.connectAdb();
  expect(performance.now() - before).toBeLessThan(5000);
  expect(f.state.error).toBeUndefined();
  expect(f.state.screen).toBe('choose');
  expect(handed).toEqual([mirror]);
}, 10_000);

it('a first start that stops and goes on is counted as finished, as the next try', async () => {
  const { f, mirror, handed, counted } = await firstStart(async (run, cmd) => run(cmd));
  const { run } = mirror;
  mirror.run = async () => { throw new Error('something Kiln has no words for'); };
  const stopping = f.connectAdb();
  await stopping;
  expect(f.state.screen).toBe('error');
  mirror.run = run;
  f.tryAgain();
  await f.connectAdb();
  expect(handed).toEqual([mirror]);
  expect(counted().map((x) => [x.result, x.try])).toEqual([['failure', 1], ['success', 2]]);
}, 20_000);
