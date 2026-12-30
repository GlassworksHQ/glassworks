// Kiln's ?demo=… and tests only; the real install is recipe.ts (the app over adb) and flash.ts (the image over
// fastboot). A simulated Mirror for each of Kiln's device demos, built from this package's fakes (test/fakes.ts): Kiln's
// demos click through its sessions, and this is the device behind them. The frame Kiln installs never carries it.
import type { PanelShell } from '@glassworks/adb';
import { FakeKeySocket, fakeApk } from '@glassworks/app-adb/fakes';
import { sha256Hex, type DeviceSim, type FastbootLike, type FileOrigin, type InPlaceCode, type InPlaceSim } from '@glassworks/kiln-core';
import {
  FAKE_SERIAL, FakeMirror, FakeStockAgent, FakeTwoStageFastboot, FirstBootMirror, MIRROR_KIOSK, buildFakeGwsbBundle, fakeJarBytes, fakeMirrorApk,
  type FakeMirrorOptions,
} from '../test/fakes';
import design from '../../design/installer.json';
import { SYSTEM_BYTES, USERDATA_BYTES } from './flash';
import { GLASSWORKS } from './app';
import { ORIGINAL_BOOT, STOCK_BOOT_ANIMATION_PATH } from './bootstill';
import { ORIGINAL_JAR, bundleBoot, bundleExtents, mirrorInPlace } from './inplace';
import { HIDDEN_HOMES, PREVIOUS_HOME } from './recipe';
import { STOCK_SERVICES_JAR_PATH, buildSurgicalSparseImageFiles } from './stock';

const never = <T>() => new Promise<T>(() => {});

/** What the stand-in stage writes: a marker, then the run's secret, as the simulated agent reads it back off userdata. */
const STAGE_MARK = new TextEncoder().encode('KILN-DEMO-STAGE\n');

/** A Blob's bytes, in a browser, in Node, and in jsdom (whose Blob has no arrayBuffer). */
function bytesOf(b: Blob): Promise<Uint8Array> {
  if (typeof b.arrayBuffer === 'function') return b.arrayBuffer().then((x) => new Uint8Array(x));
  return new Promise((resolve, reject) => {
    const r = new FileReader();
    r.onload = () => resolve(new Uint8Array(r.result as ArrayBuffer));
    r.onerror = () => reject(r.error ?? new Error('could not read the stage image'));
    r.readAsArrayBuffer(b);
  });
}

/** The run's secret, out of a stand-in stage image (undefined for anything else). */
async function stageSecret(blob: Blob): Promise<Uint8Array | undefined> {
  const b = await bytesOf(blob);
  if (b.length !== STAGE_MARK.length + 32 || STAGE_MARK.some((x, i) => b[i] !== x)) return undefined;
  return b.slice(STAGE_MARK.length);
}

/** The made-up boot animation: two blocks, each saying whose it is, so one cut short between them shows. */
const LULULEMONS = 0x4c, OURS = 0x47;
const animation = (first: number, second = first) => { const b = new Uint8Array(8192); b.fill(first, 0, 4096); b.fill(second, 4096); return b; };
const SIM_ANIMATION = { original: animation(LULULEMONS), ours: animation(OURS), torn: animation(OURS, LULULEMONS) };
const animationOrigin = (b: Uint8Array): FileOrigin => (b.length !== 8192 || b[0] !== b[4096] ? 'unknown' : b[0] === LULULEMONS ? 'original' : b[0] === OURS ? 'changed' : 'unknown');

/**
 * A file on the simulated system partition after a sparse image is written over it: each RAW or FILL chunk's bytes that
 * fall in the file's extents (where the file sits on the partition) land in the file, the rest of it stays.
 */
function writeSparseOverFile(sparse: Uint8Array, extents: readonly { logical: number; physical: number; length: number }[], file: Uint8Array): Uint8Array {
  const out = file.slice();
  const v = new DataView(sparse.buffer, sparse.byteOffset, sparse.byteLength);
  const fileHeader = v.getUint16(8, true), chunkHeader = v.getUint16(10, true), blockSize = v.getUint32(12, true), chunks = v.getUint32(20, true);
  let o = fileHeader, block = 0;
  for (let c = 0; c < chunks; c++) {
    const type = v.getUint16(o, true), count = v.getUint32(o + 4, true), total = v.getUint32(o + 8, true);
    const start = block * blockSize, end = (block + count) * blockSize, body = o + chunkHeader;
    if (type === 0xcac1 || type === 0xcac2) {
      for (const e of extents) {
        const from = Math.max(start, e.physical), to = Math.min(end, e.physical + e.length);
        for (let at = from; at < to; at++) {
          out[e.logical + at - e.physical] = type === 0xcac1 ? sparse[body + at - start]! : sparse[body + ((at - start) % 4)]!;
        }
      }
    }
    if (type !== 0xcac4) block += count;
    o += total;
  }
  return out;
}

/** The made-up jar's first bytes: a ZIP's as lululemon's own, the second one changed as an install's. */
const STOCK_FIRST = 0x50, CHANGED_FIRST = 0xaf, SECOND = 0x4b;
const isOriginal = (jar: Uint8Array) => jar[0] === STOCK_FIRST && jar[1] === SECOND;
const jarOrigin = (jar: Uint8Array): FileOrigin => (isOriginal(jar) ? 'original' : jar[0] === CHANGED_FIRST ? 'changed' : 'unknown');

/**
 * The stand-in for the services.jar patch: one byte says the jar is changed, the next whose key it trusts (a key whose
 * comment says `other` is another computer's). A key that says `newer` patches as a later Kiln might: a byte more. One
 * that says `leave` leaves the boot animation alone, as an install without Kiln's own does.
 */
export function simPatchedJar(jar: Uint8Array, adbKey: string): Uint8Array {
  const out = jar.slice();
  out[0] = CHANGED_FIRST;
  out[1] = /other/.test(adbKey) ? SECOND ^ 1 : SECOND;
  const third = out.at(2);
  if (third !== undefined && /newer/.test(adbKey)) out[2] = third ^ 1;
  return out;
}

/**
 * The Mirror's real in-place code with stand-ins where it needs the device's own files: the stage is a marker and the
 * secret (no ext4 to build), and the build patches nothing (the bundle's jar is made up) but lays the same surgical
 * images over the bundle's own extents, so Kiln's checks run on them as on a real Mirror.
 */
export const simInPlaceCode: InPlaceCode = {
  ...mirrorInPlace(design.device.words),
  assets: [],
  async stage({ secret }) { return new Blob([STAGE_MARK, secret as Uint8Array<ArrayBuffer>]); },
  async build(bundle, o) {
    const dv = new DataView(bundle.buffer, bundle.byteOffset, bundle.byteLength);
    const metaLen = dv.getUint32(4, true);
    const meta = JSON.parse(new TextDecoder().decode(bundle.subarray(12, 12 + metaLen))) as Parameters<typeof bundleExtents>[0];
    const jar = bundle.slice(12 + metaLen);
    const extents = bundleExtents(meta, jar.length);
    const patched = simPatchedJar(jar, o.adbKey); // a stand-in change, inside the file's own blocks
    const stock = await bundleBoot(meta);
    const boot = 'skip' in stock || /leave/.test(o.adbKey) ? undefined : stock;
    const ours = SIM_ANIMATION.ours;
    const systemBytes = o.partitionBytes.system ?? SYSTEM_BYTES;
    const sparse = (b: Uint8Array, anim?: Uint8Array) => new Blob([buildSurgicalSparseImageFiles(systemBytes, [{ extents, data: b }, ...(boot && anim ? [{ extents: boot.extents, data: anim }] : [])]) as Uint8Array<ArrayBuffer>]);
    const patchedSha256 = await sha256Hex(patched);
    return {
      writes: { 'system-in-place': sparse(patched, ours), userdata: new Blob([new Uint8Array(4096)]) },
      restore: sparse(jar, boot?.data),
      // the real build's manifest shape (servicesJar, its original kept as a file): the way back checks the restore against it
      manifest: { version: 1, createdAt: new Date().toISOString(), systemBytes, servicesJar: { path: STOCK_SERVICES_JAR_PATH, size: jar.length, originalSha256: await sha256Hex(jar), patchedSha256, extents,
        origFile: ORIGINAL_JAR, restoreSparse: 'restore-services.sparse' },
        ...(boot ? { bootAnimation: { path: STOCK_BOOT_ANIMATION_PATH, size: boot.data.length, originalSha256: boot.sha256, patchedSha256: await sha256Hex(ours), extents: boot.extents, origFile: ORIGINAL_BOOT } } : {}) },
      files: { [ORIGINAL_JAR]: jar, ...(boot ? { [ORIGINAL_BOOT]: boot.data } : {}) },
      readBack: [{ path: STOCK_SERVICES_JAR_PATH, sha256: patchedSha256, size: patched.length }, ...(boot ? [{ path: STOCK_BOOT_ANIMATION_PATH, sha256: await sha256Hex(ours), size: ours.length }] : [])],
    };
  },
  restoreOrigin: {
    files: [STOCK_SERVICES_JAR_PATH, STOCK_BOOT_ANIMATION_PATH],
    of: async (path, b) => (path === STOCK_BOOT_ANIMATION_PATH ? animationOrigin(b) : jarOrigin(b)),
  },
  ownWifiGone: async (p) => (await p.run(`pm list packages ${GLASSWORKS.package}`)).out.includes(GLASSWORKS.package) || await p.pull?.(STOCK_SERVICES_JAR_PATH).then((x) => jarOrigin(x) === 'changed', () => false) === true,
  async changedByInstall(path, original, got) {
    const want = simPatchedJar(original, '');
    return path === STOCK_SERVICES_JAR_PATH && isOriginal(original) && got.length === want.length && got.every((x, i) => i === 1 || x === want[i]);
  },
  // the way back's fresh userdata, as a stand-in of one block (the real one is a whole empty filesystem)
  wayBack: {
    partitions: ['userdata'],
    async build() { return { writes: { userdata: new Blob([new Uint8Array(4096)]) }, what: 'userdata: fresh, as after a factory reset' }; },
  },
};

/**
 * A stock Mirror through its in-place install: its two fastboot sessions (FakeTwoStageFastboot), the setup agent the
 * stage starts (FakeStockAgent: its HTTP server and Bluetooth, signing with the secret it read off userdata), and adb
 * with this browser's key after the install (FakeMirror, nothing of the community image on it).
 */
export const simInPlace: InPlaceSim = {
  serial: FAKE_SERIAL,
  userdataBytes: USERDATA_BYTES,
  bundle: async ({ secret, tampered, otherDevice }) => (await buildFakeGwsbBundle({ secret, corruptHmac: tampered, ...(otherDevice ? { serialno: '0000fake02' } : {}) })).bytes,
  code: simInPlaceCode,
  device(o) {
    const fb = new FakeTwoStageFastboot({ serialno: FAKE_SERIAL, systemBytes: SYSTEM_BYTES, userdataBytes: USERDATA_BYTES });
    let secret: Uint8Array | undefined;
    let stageWritten = false; // since the last restart, in the first install or a later one
    let agent: FakeStockAgent | undefined;
    let installed = false;
    // the system's files as the running system shows them (from the agent's bundle on), and where they sit on the partition
    type Shown = { bytes: Uint8Array; extents: { logical: number; physical: number; length: number }[] };
    let jar: Shown | undefined;
    let anim: Shown = { bytes: SIM_ANIMATION[o.animation ?? 'original'], extents: [{ logical: 0, physical: 4096 * 200, length: 8192 }] };
    const shown = (path: string) => (path === STOCK_SERVICES_JAR_PATH ? jar : path === STOCK_BOOT_ANIMATION_PATH ? anim : undefined);
    const tick = o.tick ?? (async () => {});
    // after the install, adb with this browser's key; it can restart into fastboot (the way back's restart). A fresh
    // userdata written in the second session or later (the install's, or the way back's) is a device with no app data:
    // no app, no Device Owner, nothing hidden, as after a factory reset
    const fresh = () => Object.assign(new FakeMirror({ kiosk: 'none', serialno: FAKE_SERIAL }), {
      rebootToBootloader: async () => { installed = false; },
      // `ls '<path>'`, as toybox answers it: the way back asks when a file won't read, to tell a file that's gone
      async run(this: FakeMirror, cmd: string) {
        // Kiln quotes the path (one shell argument): `ls '<path>'`
        const path = /^ls '([^']*)'$/.exec(cmd)?.at(1);
        if (path !== undefined) return shown(path) ? { out: `${path}\n`, code: 0 } : { out: `ls: ${path}: No such file or directory\n`, code: 1 };
        return FakeMirror.prototype.run.call(this, cmd);
      },
      // adb's sync: the system's files as the last write left them
      async pull(path: string) {
        if (o.unreadable) throw new Error(`${path}: Permission denied`);
        const f = shown(path);
        if (!f) throw new Error(`${path}: No such file or directory`);
        return f.bytes.slice();
      },
    });
    let mirror = fresh();
    const lanMode = o.lan ?? 'ok';
    const fastboot = (): FastbootLike => {
      if (!fb.connected) fb.nextSession();
      return {
        getvar: (n) => fb.getvar(n),
        partitionSize: (n) => fb.partitionSize(n),
        async flashBlob(partition, blob, onProgress) {
          await tick(150);
          await fb.flashBlob(partition, blob, onProgress);
          if (partition === 'userdata') {
            secret = await stageSecret(blob);
            stageWritten = !!secret;
            if (!secret) mirror = fresh();
          }
          if (partition === 'system') {
            installed = true;
            if (!o.systemNotTaken) {
              const image = await bytesOf(blob);
              const over = (f: Shown): Shown => ({ ...f, bytes: writeSparseOverFile(image, f.extents, f.bytes) });
              if (jar) jar = over(jar);
              anim = over(anim);
            }
          }
        },
        async reboot() {
          await fb.reboot();
          // the stage's restart: the agent comes up, signing with the secret it found on userdata
          if (secret && stageWritten) {
            stageWritten = false;
            const now = jar?.bytes ?? (o.already ? simPatchedJar(fakeJarBytes(), 'other') : undefined);
            const b = await buildFakeGwsbBundle({ secret, corruptHmac: o.tampered, bootAnimation: anim.bytes, ...(now ? { jarBytes: now } : {}), ...(o.refusedBuild ? { servicesOdexFound: true } : {}) });
            jar ??= { bytes: b.jarBytes.slice(), extents: (b.meta.fiemap as { extents: { logical: number; physical: number; length: number }[] }).extents };
            agent = new FakeStockAgent(b, { lanMode, bleUnavailable: o.bluetooth === false, ...(o.bleFrameDelayMs ? { bleFrameDelayMs: o.bleFrameDelayMs } : {}) });
          } else if (installed) agent = undefined;
        },
      };
    };
    return {
      fastboot,
      fetch: ((input: RequestInfo | URL, init?: RequestInit) => (agent ? agent.fakeFetch(input, init) : Promise.reject(new TypeError('Failed to fetch')))) as typeof fetch,
      bluetooth: {
        getAvailability: async () => o.bluetooth !== false,
        requestDevice: async (opts: RequestDeviceOptions) => {
          if (!agent) throw new DOMException('User cancelled the requestDevice() chooser.', 'NotFoundError');
          return agent.fakeBluetooth.requestDevice(opts);
        },
      },
      adb: () => mirror,
      staged: () => !!agent,
    };
  },
};

export const kilnSim: DeviceSim = {
  /** The Panes step's cards as Glassworks' legacy build on the Mirror shows them (each pane's PaneChoice), for ?demo=setup-panes */
  panes: [
    { id: 'assist', title: 'Voice', detail: 'Ask for things out loud', on: true },
    { id: 'sendspin', title: 'Music', detail: 'Play music here', on: true },
    { id: 'notifications', title: 'Notifications', detail: 'Alerts from your home', on: false },
    { id: 'camera', title: 'Camera', detail: 'Sees you walk up', on: false },
    { id: 'bluetooth-proxy', title: 'Bluetooth proxy', detail: 'Pick up nearby sensors', on: false },
  ],
  async appDevice(demo, { fast }) {
    // a Mirror Kiln flashed (a fresh userdata, no community kiosk); done-unconfirmed: the kiosk as Glass Panes' userdata has it,
    // a device admin Android won't hide; the undo demos: the kiosk with its admin off, hidden by an install
    const o: FakeMirrorOptions = { delayMs: fast ? 0 : 120, kiosk: demo === 'done-unconfirmed' ? 'admin' : demo.startsWith('undo-') ? 'app' : 'none' };
    if (demo === 'checks-fail') Object.assign(o, { sdk: 29, release: '10', platform: 'sun50iw10' });
    if (demo === 'undo-done' || demo === 'undo-pending') o.installed = 600;
    if (demo === 'error') o.installFails = 'Failure [INSTALL_FAILED_OLDER_SDK]';
    const mirror = new FakeMirror(o);
    if (demo === 'undo-done' || demo === 'undo-pending') {
      // as an install leaves it: the kiosk hidden and recorded; undo-pending: the image's launcher left visible too
      mirror.files.set(PREVIOUS_HOME, `${MIRROR_KIOSK}\n`);
      mirror.hidden.add('com.nimrod.mirrorkiosk');
      if (demo === 'undo-done') mirror.hidden.add('com.android.launcher3');
      mirror.files.set(HIDDEN_HOMES, demo === 'undo-done' ? 'com.android.launcher3 com.nimrod.mirrorkiosk\n' : 'com.nimrod.mirrorkiosk\n');
    }
    if (demo === 'installing') mirror.push = () => never(); // stays on the copy
    return mirror;
  },
  apk: () => fakeMirrorApk(), // a stand-in: the legacy app's manifest and nothing else
  apkName: 'generic-android-legacy.apk',
  wrongApk: () => fakeApk('com.nimrod.mirrorkiosk'),
  wrongApkName: 'mirror-kiosk-v0.12.0.apk',
  systemBytes: SYSTEM_BYTES,
  wrongSystemBytes: 0x40000000,
  fastboot(system, { fails, stuck, tick }): FastbootLike {
    return {
      async getvar(n) { if (n === 'product') return 'MSM8916'; if (n === 'max-download-size') return '0x10000000'; throw new Error('FAIL'); },
      async partitionSize(n) { return n === 'system' ? system : USERDATA_BYTES; },
      async flashBlob(_, __, onProgress = () => {}) {
        if (fails) throw new Error('flash:system: FAILed (remote: write failed)');
        if (stuck) { onProgress(0.63); return never(); }
        for (let i = 1; i <= 8; i++) { await tick(150); onProgress(i / 8); }
      },
      async reboot() {},
    };
  },
  firstStart({ hideFails, noHome, socket, key }) {
    const m = new FirstBootMirror();
    m.hideFails = !!hideFails;
    m.noHome = !!noHome;
    return socket ? m.withKeySocket(new FakeKeySocket(key)) : m;
  },
  running({ socket, key }): PanelShell {
    const m = new FakeMirror({ installed: 600 });
    if (socket) m.withKeySocket(new FakeKeySocket(key));
    return Object.assign(m, { rebootToBootloader: async () => {} });
  },
  inPlace: simInPlace,
};
