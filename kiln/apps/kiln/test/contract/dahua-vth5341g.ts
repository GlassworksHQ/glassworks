// The Dahua VTH5341G-W's flow for the contract: the real Session, InstallFlow, registry and routes, with the frame's
// real recipe and kiln-core's real RockUsbMaskromLoader and RockUsbDirectInstaller, on rockusb's simulated PX30.
import { vi } from 'vitest';
import type { PanelShell } from '@glassworks/adb';
import {
  Assets, REFRACT, RockUsbDirectInstaller, RockUsbMaskromLoader, releaseFileUrl, toHex,
  type BackupFile, type BackupMeta,
} from '@glassworks/kiln-core';
import { MASKROM_REQ_USBPLUG, Opcode, type RockUsbTransport } from '@glassworks/rockusb';
import { HOME, SIM_LAYOUT, vthRecipe } from '@glassworks/dahua-vth5341g-installer';
import { FakeVthAndroid, fakeVth, type FakeVth } from '@glassworks/dahua-vth5341g-installer/fakes';
import { kilnFrame } from '@glassworks/dahua-vth5341g-installer/kiln';
import { kilnSim } from '@glassworks/dahua-vth5341g-installer/sim';
import { frameAssets } from '../../src/wizard/assets';
import { simulatedPanel } from '../../src/wizard/demo';
import { Session } from '../../src/wizard/session';
import type { Step } from '../../src/wizard/routes';
import {
  Clicks, REFUSED, STALL_MS, UNPLUGGED, body, fastSleep, never, stagedManifest, tick, type Driver, type Knobs, type Look, type Page, type World, type Write,
} from './harness';
import { noPanel } from '../closed-list';

const BASE = '/dahua-vth5341g';
const enc = new TextEncoder();
const BLOBS: Record<string, Uint8Array> = {
  'px30-ddr': new Uint8Array(2048).fill(0x11),
  'px30-usbplug': new Uint8Array(4096).fill(0x22),
  magisk: enc.encode('magisk'),
  'vth-rc': enc.encode('service glassworks_agent /system/bin/sh ${MAGISKTMP}/glassworks_loader.sh run agent\n'),
  'vth-frame-sh': enc.encode('FRAME_ID=dahua-vth5341g\nPKG=dev.glassworks.dahua_vth5341g\n'),
  'loader-sh': enc.encode('#!/system/bin/sh\n'),
  'agent-lib-sh': enc.encode('# shared agent lib\n'),
  'vth-agent-sh': enc.encode('#!/system/bin/sh\n'),
  'update-sh': enc.encode('#!/system/bin/sh\n'),
  'firstboot-sh': enc.encode('#!/system/bin/sh\n'),
  'vth-rro-hotspot-name': enc.encode('rro-hotspot'),
  'vth-rro-boot-strings': enc.encode('rro-boot-strings'),
  'xl-verify': enc.encode('verify --hybrid'),
  'bundle-keys': enc.encode(`${'ab'.repeat(32)} ${'cd'.repeat(32)}\n`),
};
const RELEASE = { tag: 'dahua-vth5341g-v0.1.0', version: '0.1.0', assets: ['glassworks-dahua-vth5341g-arm64-v8a-0.1.0.apk'] };
const APK = enc.encode('glassworks');

function world(k: Knobs): World {
  const writes: Write[] = [];
  const fired = { refused: 0, dropped: false, stalled: false, reloaded: false, releaseApk: false };
  const partial = new Set<string>();
  const w: World = { writes, partial, fired, reloadNow: false, load: () => load() };
  const reloadAt = <T>(step: string): Promise<T> | undefined => {
    if (k.reloadIn !== step || fired.reloaded) return undefined;
    fired.reloaded = true;
    w.reloadNow = true;
    return never<T>();
  };

  let panel: Promise<FakeVth> | undefined;
  const vth = () => (panel ??= fakeVth({ layout: SIM_LAYOUT, startInMaskrom: true }));
  let mode: 'maskrom' | 'usbplug' | 'loader' | 'android' | 'off' = 'maskrom';
  let appIn = false;
  const android = new FakeVthAndroid();

  const link = (x: FakeVth): RockUsbTransport => {
    let dead = false;
    let write: { lba: number; sectors: number } | undefined;
    return {
      get isMaskrom() { return x.device.isMaskrom || mode === 'usbplug'; },
      async controlOut(req, index, data) {
        if (dead) throw new Error(UNPLUGGED);
        await x.device.controlOut(req, index, data);
        // usbplug starts after its last, short piece, and the panel leaves USB for it
        if (index === MASKROM_REQ_USBPLUG && data.length < 4096) { dead = true; mode = 'usbplug'; }
      },
      async bulkOut(data) {
        if (dead) throw new DOMException(UNPLUGGED, 'NotFoundError');
        if (data.length === 31 && data[0] === 0x55 && data[1] === 0x53 && data[2] === 0x42 && data[3] === 0x43) {
          const v = new DataView(data.buffer, data.byteOffset + 15);
          write = data[15] === Opcode.WriteLba ? { lba: v.getUint32(2, false), sectors: v.getUint16(7, false) } : undefined;
          if (data[15] === Opcode.ResetDevice) {
            const subcode = data[16];
            await x.device.bulkOut(data);
            mode = subcode === 6 ? 'loader' : 'android';
            return;
          }
        }
        await x.device.bulkOut(data);
      },
      async bulkIn(n) {
        if (dead) throw new Error(UNPLUGGED);
        const got = await x.device.bulkIn(n);
        if (n === 13 && write) {
          write = undefined;
          if (k.dropUsbIn === 'install' && !fired.dropped) {
            fired.dropped = true;
            dead = true;
            mode = 'off';
            partial.add('boot');
            throw new Error(UNPLUGGED);
          }
          partial.delete('boot');
          writes.push({ what: 'write boot', step: 'install' });
        }
        return got;
      },
      close: async () => {},
    };
  };

  const real = vthRecipe({ layout: SIM_LAYOUT, isPatched: async (b) => b[b.length - 1] === 1 });
  const recipe: typeof real = {
    ...real,
    fel: {
      ...real.fel,
      checkChip: (dev) => reloadAt<string>('connect') ?? real.fel.checkChip(dev),
    },
    patchBoot: async ({ backup }) => {
      const r = reloadAt<Uint8Array>('install');
      if (r) return r;
      const b = backup.get('boot')!.slice();
      b[b.length - 1] = 1;
      return b;
    },
  };

  const sim = simulatedPanel({ frame: kilnFrame, sim: kilnSim }, false, true, null);
  const shell: PanelShell = {
    ...sim,
    push: async () => {},
    async run(cmd, signal) {
      if (/^pm install /.test(cmd)) {
        appIn = true;
        await android.run(cmd);
        writes.push({ what: 'install the app', step: 'app' });
        const r = reloadAt<{ out: string; code: number }>('app');
        return r ?? { out: 'Success\n', code: 0 };
      }
      const r = await android.run(cmd);
      return r.out ? r : sim.run(cmd, signal);
    },
  };
  const adb = async () => {
    if (mode !== 'android') return undefined;
    const r = reloadAt<never>('first-boot');
    if (r) return r;
    if (fired.refused < (k.refuseAuth ?? 0)) { fired.refused++; throw new Error(REFUSED); }
    return shell;
  };

  const saved: { meta: BackupMeta; files: BackupFile[] }[] = [];
  const manifest = stagedManifest('dahua-vth5341g', BLOBS);
  const apkSum = crypto.subtle.digest('SHA-256', APK as Uint8Array<ArrayBuffer>).then(toHex);
  const fetch = (async (url: string) => {
    if (url.endsWith('manifest.json')) return new Response(JSON.stringify({ generated: '', assets: await manifest }));
    if (url === `/api/release/${kilnFrame.apk!.line}/latest`) return Response.json({ release: { ...RELEASE, digests: { [RELEASE.assets[0]!]: await apkSum } } });
    if (url === releaseFileUrl(REFRACT, RELEASE.tag, `${RELEASE.assets[0]}.sha256`)) return new Response(`${await apkSum}  ${RELEASE.assets[0]}\n`);
    const isApk = url === releaseFileUrl(REFRACT, RELEASE.tag, RELEASE.assets[0]!);
    if (isApk) fired.releaseApk = true;
    const bytes = isApk ? APK : BLOBS[url.replace(/^.*\/(.*)\.bin$/, '$1')];
    if (!bytes) return new Response('not found', { status: 404 });
    if (k.stall && !fired.stalled) { fired.stalled = true; return body(bytes, true); }
    return body(bytes);
  }) as typeof globalThis.fetch;

  let prev: { session: Session; url: Step } | undefined;

  async function load(): Promise<Page> {
    prev?.session.close();
    vi.resetModules();
    const x = await vth();
    const { registry } = await import('../../src/wizard/registry');
    const routes = await import('../../src/wizard/routes');
    const assets = frameAssets(kilnFrame, new Assets<string>('/assets/', fetch, { stallMs: STALL_MS }), fetch, { stallMs: STALL_MS, sleep: fastSleep });
    const installer = async () => RockUsbDirectInstaller.open(link(x), SIM_LAYOUT);
    const session = new Session({
      recipe, frame: kilnFrame, simulated: true, sleep: fastSleep,
      devices: {
        knownFastboot: async () => (mode === 'loader' ? installer() : undefined),
        requestFastboot: async () => { if (mode !== 'loader') throw new DOMException('No device selected.', 'NotFoundError'); return installer(); },
        knownAdb: adb,
        requestAdb: async () => { const p = await adb(); if (!p) throw noPanel(); return p; },
      },
      requestFel: async () => {
        if (mode === 'off') {
          // Simulates re-plugging into stock U-Boot Loader or MaskROM on retry.
          mode = x.device.isMaskrom ? 'maskrom' : 'loader';
        }
        return new RockUsbMaskromLoader(link(x), fastSleep, { known: async () => undefined, request: async () => link(x) });
      },
      asset: (n, p) => assets.asset(n, p),
      hasAsset: (n) => assets.hasAsset(n),
      fetchAhead: assets.fetchAhead,
      backups: {
        save: async (meta, files) => { saved.push({ meta, files }); },
        original: async () => saved[saved.length - 1]?.meta,
        files: async (meta) => saved.find((s) => s.meta.id === meta.id)?.files ?? [],
      },
      loadKey: async () => ({ publicKey: 'QAAAAcontract kiln@contract' }) as never,
      openTab: () => null,
      confirm: () => true,
      download: () => {},
    });
    registry.set({ base: BASE, name: kilnFrame.name, session });
    if (prev) {
      const d = routes.onNavigate(session.store.state, session.started, prev.url);
      if (d.kind === 'enter') void session.click('route', () => session.route(routes.ENTRIES[d.step]!.route));
    }
    const clicks = new Clicks();
    let asks = 0;
    let asked = false;
    const goal = () => appIn && android.home === HOME;
    const byProgress = (overall: number) => (overall < 0.05 ? 'connect' : 'install');
    const page: Page = {
      look(): Look {
        const s = session.store.state;
        if (s.ask && !asked) asks++;
        asked = !!s.ask;
        if (s.screen === 'error') return { end: 'error' };
        if (s.screen === 'done') return { end: 'done', goal: goal() };
        if (s.ask && !s.ask.busy && !s.ask.error) return clicks.act(`ask ${asks}`, () => session.asks.click());
        if (s.samePanel) return clicks.act('same panel', () => { session.answerSamePanel('same'); }); // after a reload, Kiln can't tell
        if (s.screen === 'connect' && s.flow === 'install') return clicks.act('connect', () => session.click('connect', () => session.connectFel()));
        if (s.screen === 'setup') {
          const st = s.setup;
          if (st.phase === 'settings' && st.error) return { end: 'error' };
          if (st.phase === 'settings' && !st.installing) {
            return clicks.act('settings', () => session.click('install-app', () => session.installApp({ clock24: true, keyboard: false })));
          }
          if (st.phase === 'wifi') return st.unreachable ? { end: 'error' } : { end: 'done', goal: goal() };
        }
        return 'wait';
      },
      step() {
        const s = session.store.state;
        if (s.screen === 'connect') return 'connect';
        if (s.screen === 'firing') return byProgress(s.progress.overall);
        if (s.screen === 'setup') return s.setup.phase === 'waiting' ? 'first-boot' : 'app';
        if (s.screen === 'error') {
          const at = s.failure?.at ?? 1;
          return at <= 1 ? 'connect' : at === 2 ? byProgress(s.progress.overall) : at === 3 ? 'first-boot' : 'app';
        }
        return 'app';
      },
      async retry() {
        clicks.reset();
        const f = session.store.state.failure!;
        if (f.at >= 3) void session.click('resume', () => session.route('resume'));
        else session.store.dispatch({ type: 'go', screen: 'connect' });
        await tick();
      },
      remembers: () => session.store.state.changed !== undefined,
      snapshot: () => JSON.stringify({ ...session.store.state, log: session.store.state.log.length }),
      close: () => session.close(),
    };
    prev = { session, url: 'start' };
    session.store.subscribe(() => { if (prev?.session === session) prev.url = routes.canonical(session.store.state); });
    return page;
  }

  return w;
}

export const dahuaVth5341g: Driver = { id: 'dahua-vth5341g', frame: 'dahua-vth5341g', flow: 'install', world };
