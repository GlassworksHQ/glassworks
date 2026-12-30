// The NSPanel Pro 120's flow for the contract: the real Session, InstallFlow, registry and routes (as useRouteSync uses
// them), with the frame's real recipe and kiln-core's real RockUSB loader and installer link, on rockusb's simulated
// Loader (the read wall, the two legacy loader copies, Loader again after a reset with the temporary loader in Copy A).
// Only the boot patch is faked (bootpatch's wasm doesn't load under jsdom). Its Android is the frame's fake adb shell, so
// HOME is read off the fake. A reload is a new page load: fresh modules, the same sessionStorage, the same backups and
// the same panel. The person's physical step is the frame's: bridge the UBOOT pad to GND and plug the internal
// micro-USB in (a cold start of the Loader) when Connect asks.
import { vi } from 'vitest';
import type { PanelShell } from '@glassworks/adb';
import { Assets, REFRACT, RockUsbInstaller, RockUsbLoader, releaseFileUrl, toHex, type BackupFile, type BackupMeta } from '@glassworks/kiln-core';
import { Opcode, RockUsbDevice, type RockUsbTransport } from '@glassworks/rockusb';
import { NSPANEL_APP, SIM_LAYOUT, loaderFrom, nspanelRecipe } from '@glassworks/sonoff-nspanel-pro-120-installer';
import { SimPanel, fakeNspanel, testApk, type FakeNspanel } from '@glassworks/sonoff-nspanel-pro-120-installer/fakes';
import { kilnFrame } from '@glassworks/sonoff-nspanel-pro-120-installer/kiln';
import { kilnSim } from '@glassworks/sonoff-nspanel-pro-120-installer/sim';
import { frameAssets } from '../../src/wizard/assets';
import { simulatedPanel } from '../../src/wizard/demo';
import { Session } from '../../src/wizard/session';
import type { Step } from '../../src/wizard/routes';
import {
  Clicks, REFUSED, STALL_MS, UNPLUGGED, body, fastSleep, never, stagedManifest, tick, type Driver, type Knobs, type Look, type Page, type World, type Write,
} from './harness';

const BASE = '/sonoff-nspanel-pro-120';
const HOME = NSPANEL_APP.home;
const enc = new TextEncoder();
const BLOBS: Record<string, Uint8Array> = {
  magisk: enc.encode('magisk'),
  'ns-rc': enc.encode('service glassworks_agent /system/bin/sh ${MAGISKTMP}/glassworks_loader.sh run agent\n'),
  'ns-frame-sh': enc.encode('FRAME_ID=sonoff-nspanel-pro-120\nPKG=dev.glassworks.nspanel_pro_120\n'),
  'ns-agent-sh': enc.encode('#!/system/bin/sh\n'),
  'ns-radio-sh': enc.encode('# radio helper\n'),
  'ns-serial-bridge': enc.encode('serial-bridge'),
  'ns-modes-sh': enc.encode('glassworks_modes.sh'),
  'ns-radio-tool': enc.encode('radio-tool'),
  'ns-otbr-agent': enc.encode('otbr-agent'),
  'ns-ot-ctl': enc.encode('ot-ctl'),
  'ns-rcp': enc.encode('rcp.gbl'),
  'ns-router': enc.encode('router.gbl'),
  'loader-sh': enc.encode('#!/system/bin/sh\n'),
  'agent-lib-sh': enc.encode('# shared agent lib\n'),
  'update-sh': enc.encode('#!/system/bin/sh\n'),
  'ns-firstboot-sh': enc.encode('#!/system/bin/sh\n'),
  'xl-verify': enc.encode('verify --hybrid'),
  'bundle-keys': enc.encode('keys\n'),
};
/** The app is not staged: it comes from the line's newest release, through Refract, as on kiln.glassworks.dev. */
const RELEASE = { tag: 'sonoff-nspanel-pro-120-v0.1.0', version: '0.1.0', assets: ['glassworks-sonoff-nspanel-pro-120-arm64-v8a-0.1.0.apk'] };
const APK = testApk();
const COPY_SECTORS = SIM_LAYOUT.loader.copyBytes / 512;
const LOADER_LBA = SIM_LAYOUT.parts.uboot!.startLba;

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

  // ---- the panel ----------------------------------------------------------------------------------
  let panel: Promise<FakeNspanel> | undefined;
  const ns = () => (panel ??= fakeNspanel({ layout: SIM_LAYOUT }));
  let mode: 'loader' | 'android' | 'off' = 'android';
  /** the step the device's writes belong to: the unlock inside the connect click's boot, else the install */
  let writing: 'unlock' | 'install' = 'install';
  let appIn = false;
  const android = new SimPanel();

  /** One USB link to the Loader: the cable dropping kills it, and a link the cable dropped stays dead. */
  const link = (x: FakeNspanel): RockUsbTransport => {
    let dead = false;
    let write: { lba: number; sectors: number } | undefined;
    return {
      async bulkOut(data) {
        if (dead) throw new Error(UNPLUGGED);
        if (data.length === 31 && data[0] === 0x55 && data[1] === 0x53 && data[2] === 0x42 && data[3] === 0x43) {
          const v = new DataView(data.buffer, data.byteOffset + 15);
          write = data[15] === Opcode.WriteLba ? { lba: v.getUint32(2, false), sectors: v.getUint16(7, false) } : undefined;
          if (data[15] === Opcode.ResetDevice) {
            await x.device.bulkOut(data);
            // a reset starts what Copy A holds: the temporary loader is Loader again, the stock one is Android
            mode = x.device.unlocked ? 'loader' : 'android';
            return;
          }
        }
        await x.device.bulkOut(data);
      },
      async bulkIn(n) {
        if (dead) throw new Error(UNPLUGGED);
        const got = await x.device.bulkIn(n);
        if (n === 13 && write) {
          const inCopyA = write.lba >= LOADER_LBA && write.lba < LOADER_LBA + COPY_SECTORS;
          write = undefined;
          if (writing === 'unlock' && k.dropUsbIn === 'unlock' && !fired.dropped) {
            // the temporary loader's sectors landed, then the cable went before their status came back
            fired.dropped = true;
            dead = true;
            mode = 'off';
            partial.add('uboot_a');
            throw new Error(UNPLUGGED);
          }
          if (inCopyA) partial.delete('uboot_a');
          writes.push({ what: inCopyA ? 'write uboot_a' : 'write boot', step: writing });
        }
        return got;
      },
      close: async () => {},
    };
  };

  /** The frame's real recipe on the simulated layout, with reload points in its steps and only the patch faked. */
  const real = nspanelRecipe({ layout: SIM_LAYOUT, loaderPin: null, isPatched: async (b) => b[b.length - 1] === 1 });
  const recipe: typeof real = {
    ...real,
    fel: {
      ...real.fel,
      checkChip: (dev) => reloadAt<string>('connect') ?? real.fel.checkChip(dev),
      boot: async (dev, loader, on) => {
        const r = reloadAt<void>('unlock');
        if (r) return r;
        writing = 'unlock';
        try { await real.fel.boot(dev, loader, on); } finally { writing = 'install'; }
      },
    },
    patchBoot: async ({ backup }) => {
      const r = reloadAt<Uint8Array>('install');
      if (r) return r;
      const b = backup.get('boot')!.slice();
      b[b.length - 1] = 1;
      return b;
    },
  };

  /** adb as Android comes up: refused while booting, the first `refuseAuth` times */
  const sim = simulatedPanel({ frame: kilnFrame, sim: kilnSim }, false, true, null);
  const shell: PanelShell = {
    ...sim,
    push: async () => {},
    async run(cmd, signal) {
      // not `simulated`: Kiln checks which panel this is, and waits for the app's sockets, as on a real one
      if (cmd === 'getprop ro.glassworks.frame.id') return { out: `${kilnFrame.id}\n`, code: 0 };
      if (/^grep -c .* \/proc\/net\/unix$/.test(cmd)) return { out: '1\n', code: 0 };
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

  // ---- this browser: its backups (IndexedDB) and the staged files ----------------------------------
  const saved: { meta: BackupMeta; files: BackupFile[] }[] = [];
  const manifest = stagedManifest('sonoff-nspanel-pro-120', BLOBS);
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
    const x = await ns();
    const { registry } = await import('../../src/wizard/registry');
    const routes = await import('../../src/wizard/routes');
    const assets = frameAssets(kilnFrame, new Assets<string>('/assets/', fetch, { stallMs: STALL_MS }), fetch, { stallMs: STALL_MS, sleep: fastSleep });
    const installer = async () => RockUsbInstaller.open(link(x), SIM_LAYOUT, loaderFrom(null));
    const session = new Session({
      recipe, frame: kilnFrame, sleep: fastSleep,
      devices: {
        knownFastboot: async () => (mode === 'loader' && x.device.unlocked ? installer() : undefined),
        requestFastboot: async () => { if (mode !== 'loader' || !x.device.unlocked) throw new DOMException('No device selected.', 'NotFoundError'); return installer(); },
        knownAdb: adb,
        requestAdb: async () => { const p = await adb(); if (!p) throw new DOMException('No device selected.', 'NotFoundError'); return p; },
      },
      // the UBOOT pad held while the internal micro-USB is plugged in: a cold start, into the Loader
      requestFel: async () => {
        await new RockUsbDevice(x.device).reset(0);
        mode = 'loader';
        return new RockUsbLoader(link(x));
      },
      asset: (n, p) => assets.asset(n, p),
      hasAsset: (n) => assets.hasAsset(n),
      fetchAhead: assets.fetchAhead,
      backups: {
        save: async (meta, files) => { saved.push({ meta, files }); },
        original: async () => saved.find(s => !s.meta.checkpoint)?.meta,
        files: async (meta) => saved.find(s => s.meta.id === meta.id)?.files ?? [],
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
    /** connect, unlock or install, by how far the flow got: unlock is the connect click's writing boot */
    const byProgress = (overall: number) => (overall < 0.01 ? 'connect' : overall < 0.05 ? 'unlock' : 'install');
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

export const nspanel: Driver = { id: 'sonoff-nspanel-pro-120', frame: 'sonoff-nspanel-pro-120', flow: 'install', world };
