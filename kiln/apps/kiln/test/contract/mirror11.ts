// The lululemon Studio Mirror 1.1's flow for the contract: the real Session, InstallFlow, registry and routes,
// with Mirror 1.1's recipe hardware steps on a fake panel (WebSerial U-Boot -> RAM helper ADB -> patched boot_b +
// 4 KiB 0x400000 U-Boot env -> real provisioning over ADB). Downloads go through kiln-core's Assets so its stall
// watchdog is exercised.
import { appIsOn } from '@glassworks/app-adb/fakes';
import { vi } from 'vitest';
import type { PanelShell } from '@glassworks/adb';
import {
  HOME,
  UBOOT_ENV_SIZE,
  mirror11 as mirror11RecipeReal,
  type AssetName,
  type Mirror11Loader,
  type SetUpOptions,
} from '@glassworks/lululemon-mirror-1.1-installer';
import { kilnFrame as mirror11Ui } from '@glassworks/lululemon-mirror-1.1-installer/kiln';
import { kilnSim as mirror11Demo } from '@glassworks/lululemon-mirror-1.1-installer/sim';
import {
  Assets,
  REFRACT,
  releaseFileUrl,
  toHex,
  type AppResult,
  type BackupFile,
  type BackupMeta,
  type InstallerLink,
  type Recipe,
} from '@glassworks/kiln-core';
import { frameAssets } from '../../src/wizard/assets';
import { demoBootImage, simulatedPanel } from '../../src/wizard/demo';
import { Session } from '../../src/wizard/session';
import type { Step } from '../../src/wizard/routes';
import {
  Clicks,
  REFUSED,
  STALL_MS,
  UNPLUGGED,
  body,
  fastSleep,
  never,
  stagedManifest,
  tick,
  type Driver,
  type Knobs,
  type Look,
  type Page,
  type World,
  type Write,
} from './harness';

const BASE = '/lululemon-mirror-1.1';
const enc = new TextEncoder();
const BLOBS: Partial<Record<AssetName, Uint8Array>> = {
  magisk: enc.encode('magisk'),
  'mirror11-rc': enc.encode('service glassworks_agent /system/bin/sh ${MAGISKTMP}/glassworks_loader.sh run agent\n'),
  'mirror11-frame-sh': enc.encode('FRAME_ID=lululemon-mirror-1.1\n'),
  'loader-sh': enc.encode('#!/system/bin/sh\n'),
  'agent-lib-sh': enc.encode('# shared agent lib\n'),
  'mirror11-agent-sh': enc.encode('#!/system/bin/sh\n'),
  'update-sh': enc.encode('#!/system/bin/sh\n'),
  'firstboot-sh': enc.encode('#!/system/bin/sh\n'),
  'mirror11-verify': enc.encode('verify --hybrid'),
  'bundle-keys': enc.encode(`${'ab'.repeat(32)} ${'cd'.repeat(32)}\n`),
};
/** The app comes from the generic-android release line through Refract, as on kiln.glassworks.dev. */
const RELEASE = {
  tag: 'generic-android-v1.0.0',
  version: '1.0.0',
  assets: ['glassworks-generic-android-arm64-v8a-1.0.0.apk'],
};
const APK = enc.encode('glassworks-mirror11');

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

  let mode: 'uart' | 'ramhelper' | 'android' | 'off' = 'uart';
  let appIn = false;
  let home: string | undefined;
  const parts = new Map<string, Uint8Array>(
    mirror11RecipeReal.backup.parts.map((p) => [
      p,
      p === 'boot' || p === 'boot_b' ? demoBootImage(64 << 10) : new Uint8Array(UBOOT_ENV_SIZE),
    ]),
  );
  const sim = simulatedPanel({ frame: mirror11Ui, sim: mirror11Demo }, false, true, null);
  const shell: PanelShell = {
    ...sim,
    async run(cmd, signal) {
      // not `simulated`: Kiln checks which panel this is, and waits for the app's sockets, as on a real one
      const on = appIn ? appIsOn(cmd, mirror11Ui.appId.package) : undefined;
      if (on) return on;
      if (cmd === 'getprop ro.glassworks.frame.id') return { out: `${mirror11Ui.id}\n`, code: 0 };
      if (/^grep -c .* \/proc\/net\/unix$/.test(cmd)) return { out: '1\n', code: 0 };
      if (/^pm install /.test(cmd)) {
        appIn = true;
        writes.push({ what: 'install the app', step: 'app' });
        const r = reloadAt<{ out: string; code: number }>('app');
        return r ?? { out: 'Success\n', code: 0 };
      }
      const set = /^cmd package set-home-activity (\S+)$/.exec(cmd);
      if (set) {
        home = set[1];
        return { out: '', code: 0 };
      }
      if (/^cmd package resolve-activity /.test(cmd)) {
        return { out: `${home ?? ''}\n`, code: 0 };
      }
      return sim.run(cmd, signal);
    },
  };
  const adb = async () => {
    if (mode !== 'android') return undefined;
    const r = reloadAt<never>('first-boot');
    if (r) return r;
    if (fired.refused < (k.refuseAuth ?? 0)) {
      fired.refused++;
      throw new Error(REFUSED);
    }
    return shell;
  };
  const ramHelperLink = (): InstallerLink => {
    let dead = false;
    const alive = () => { if (dead) throw new Error(UNPLUGGED); };
    return {
      log: () => {},
      getvar: async () => { alive(); return 'mirror_v1_1'; },
      partitionSize: async (p: string) => { alive(); return parts.get(p)?.length ?? 0; },
      readPartition: async (p: string, on?: (d: number, t: number) => void) => {
        alive();
        const d = parts.get(p)!;
        on?.(d.length, d.length);
        return d.slice();
      },
      flashVerified: async (p: string, d: Uint8Array, on?: (ph: 'write' | 'verify', done: number, t: number) => void) => {
        alive();
        on?.('write', 0, d.length);
        if (p === 'boot') {
          const r = reloadAt<void>('install');
          if (r) return r;
          if (k.dropUsbIn === 'install' && !fired.dropped) {
            const half = d.length >> 1;
            parts.set('boot_b', Uint8Array.from([...d.subarray(0, half), ...parts.get('boot_b')!.subarray(half)]));
            partial.add('boot_b');
            on?.('write', half, d.length);
            fired.dropped = true;
            dead = true;
            mode = 'off';
            throw new Error(UNPLUGGED);
          }
        }
        on?.('write', d.length, d.length);
        on?.('verify', d.length, d.length);
        const target = p === 'boot' ? 'boot_b' : p;
        parts.set(target, d.slice());
        partial.delete(target);
        writes.push({ what: `flash ${target}`, step: 'install' });
      },
      reboot: async () => { alive(); mode = 'android'; },
    };
  };
  let fb = ramHelperLink();

  const recipe: Recipe<AssetName, SetUpOptions, AppResult, Mirror11Loader> = {
    ...mirror11RecipeReal,
    backup: { ...mirror11RecipeReal.backup, isPatched: async (b) => b[b.length - 1] === 1 },
    fel: {
      ...mirror11RecipeReal.fel,
      checkChip: async () => 'NXP i.MX8M Mini U-Boot OK (contract fake)',
      loader: [],
      boot: async (_dev, _loader, on) => {
        const r = reloadAt<void>('connect');
        if (r) return r;
        on(1);
        mode = 'ramhelper';
        fb = ramHelperLink();
      },
    },
    checkLayout: async () => 'partition sizes OK (contract fake)',
    patchBoot: async ({ backup }) => {
      const b = backup.get('boot')!.slice();
      b[b.length - 1] = 1;
      return b;
    },
    writesAfterBoot: async () => [{ part: 'uboot_env', data: new Uint8Array(UBOOT_ENV_SIZE), what: 'Enabling persistent boot from boot_b' }],
  };

  const saved: { meta: BackupMeta; files: BackupFile[] }[] = [];
  const manifest = stagedManifest('lululemon-mirror-1.1', BLOBS);
  const apkSum = crypto.subtle.digest('SHA-256', APK as Uint8Array<ArrayBuffer>).then(toHex);
  const fetch = (async (url: string) => {
    if (url.endsWith('manifest.json')) return new Response(JSON.stringify({ generated: '', assets: await manifest }));
    if (url === `/api/release/${mirror11Ui.apk!.line}/latest`) {
      return Response.json({ release: { ...RELEASE, digests: { [RELEASE.assets[0]!]: await apkSum } } });
    }
    if (url === releaseFileUrl(REFRACT, RELEASE.tag, `${RELEASE.assets[0]}.sha256`)) {
      return new Response(`${await apkSum}  ${RELEASE.assets[0]}\n`);
    }
    const isApk = url === releaseFileUrl(REFRACT, RELEASE.tag, RELEASE.assets[0]!);
    if (isApk) fired.releaseApk = true;
    const bytes = isApk ? APK : BLOBS[url.replace(/^.*\/(.*)\.bin$/, '$1') as AssetName];
    if (!bytes) return new Response('not found', { status: 404 });
    if (k.stall && !fired.stalled) {
      fired.stalled = true;
      return body(bytes, true);
    }
    return body(bytes);
  }) as typeof globalThis.fetch;

  let prev: { session: Session; url: Step } | undefined;

  async function load(): Promise<Page> {
    prev?.session.close();
    vi.resetModules();
    const { registry } = await import('../../src/wizard/registry');
    const routes = await import('../../src/wizard/routes');
    const assets = frameAssets(
      mirror11Ui,
      new Assets<string>('/assets/', fetch, { stallMs: STALL_MS }),
      fetch,
      { stallMs: STALL_MS, sleep: fastSleep },
    );
    const session = new Session({
      recipe,
      frame: mirror11Ui,
      sleep: fastSleep,
      devices: {
        knownFastboot: async () => (mode === 'ramhelper' ? fb : undefined),
        requestFastboot: async () => {
          if (mode !== 'ramhelper') throw new DOMException('No device selected.', 'NotFoundError');
          return fb;
        },
        knownAdb: adb,
        requestAdb: async () => {
          const p = await adb();
          if (!p) throw new DOMException('No device selected.', 'NotFoundError');
          return p;
        },
      },
      requestFel: async () => {
        mode = 'uart';
        return { log: () => {}, inspectUboot: async () => ({ partitions: [], envHex: '' }) } as unknown as Mirror11Loader;
      },
      asset: (n, p) => assets.asset(n, p),
      hasAsset: (n) => assets.hasAsset(n),
      fetchAhead: assets.fetchAhead,
      backups: {
        save: async (meta, files) => { saved.push({ meta, files }); },
        original: async () => saved[0]?.meta,
        files: async () => saved[0]?.files ?? [],
      },
      loadKey: async () => ({ publicKey: 'QAAAAcontract kiln@contract' }) as never,
      openTab: () => null,
      confirm: () => true,
      download: () => {},
    });
    registry.set({ base: BASE, name: mirror11Ui.name, session });
    if (prev) {
      const d = routes.onNavigate(session.store.state, session.started, prev.url);
      if (d.kind === 'enter') void session.click('route', () => session.route(routes.ENTRIES[d.step]!.route));
    }
    const clicks = new Clicks();
    let asks = 0;
    let asked = false;
    const page: Page = {
      look(): Look {
        const s = session.store.state;
        if (s.ask && !asked) asks++;
        asked = !!s.ask;
        if (s.screen === 'error') return { end: 'error' };
        if (s.screen === 'done') return { end: 'done', goal: appIn && home === HOME };
        if (s.ask && !s.ask.busy && !s.ask.error) return clicks.act(`ask ${asks}`, () => session.asks.click());
        if (s.samePanel) return clicks.act('same panel', () => { session.answerSamePanel('same'); }); // after a reload, Kiln can't tell
        if (s.screen === 'connect' && s.flow === 'install') return clicks.act('connect', () => session.click('connect', () => session.connectFel()));
        if (s.screen === 'setup') {
          const st = s.setup;
          if (st.phase === 'settings' && st.error) return { end: 'error' };
          if (st.phase === 'settings' && !st.installing) {
            return clicks.act('settings', () => session.click('install-app', () => session.installApp({ clock24: true, keyboard: false })));
          }
          if (st.phase === 'wifi') return st.unreachable ? { end: 'error' } : { end: 'done', goal: appIn && home === HOME };
        }
        return 'wait';
      },
      step() {
        const s = session.store.state;
        if (s.screen === 'connect') return 'connect';
        if (s.screen === 'firing') return s.progress.overall < 0.05 ? 'connect' : 'install';
        if (s.screen === 'setup') return s.setup.phase === 'waiting' ? 'first-boot' : 'app';
        if (s.screen === 'error') return ['connect', 'connect', 'install', 'first-boot'][s.failure?.at ?? 1] ?? 'app';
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
    session.store.subscribe(() => {
      if (prev?.session === session) prev.url = routes.canonical(session.store.state);
    });
    return page;
  }

  return w;
}

export const mirror11: Driver = { id: 'lululemon-mirror-1.1', frame: 'lululemon-mirror-1.1', flow: 'install', world };
