// Development and preview only (?demo=…): a simulated device running Glassworks, so every screen can be seen and
// captured without a panel. What only the frame knows of it (its faked recipe, getprops, log) comes beside the frame
// as a DemoFrame's `sim`, from its installer's sim.ts; the frame Kiln installs never has it. `?demo=run` drives the
// whole flow through the real InstallFlow and Session with a fake device behind them; the other names jump straight
// to one state.
import type { PanelShell } from '@glassworks/adb';
import type { Fastboot } from '@glassworks/fastboot';
import type { FelDevice } from '@glassworks/fel';
import { isMagiskPatched, loadCompressor, withVbmetaFlags } from '@glassworks/bootpatch';
import { BootImageRefused } from '@glassworks/bootpatch/diagnostics';
import { BACKUP_PREFIXES } from '@glassworks/frames/catalog';
import { AssetError, Assets, BCB_BYTES, LayoutMismatch, LoaderStopped, SerialStopped, BackupIntegrityError, BackupRefused, BootMismatchError, LOADER_PUT_BACK, LOADER_STORAGE_ERROR, PendingReset, STORAGE_COPY, StartupUnconfirmed, StorageNotErased, WritesRefused, WipeRefused, assertNoPendingReset, backupFile, backupZip, checkRestorable, fmtSize, wipeMessage, type BackupFile, type BackupMeta, type Heard, type InstallStop } from '@glassworks/kiln-core';
import { IMPROV_SOCKET } from '@glassworks/app-adb';
import { SETUP_SOCKET, type PaneCard, type SetupState } from '@glassworks/setup-channel';
import { PacketReader, PacketType, Rpc, State as ImprovState, frame as packet, parseResult, strings, type ByteStream } from '@glassworks/improv-serial';
import { withBase } from '../basePath';
import { FRAMES, kilnRoute } from '../frames/catalog';
import { noteStop, tieStop } from '../report/tries';
import { kilnText as t } from '../i18n/kiln';
import { backupReason } from './backupReason';
import { explain, type Written } from './explain';
import { RADIO_HOLD_MS, firstStart, removalNote, undoCanFactoryReset, undoDone, type Changed, type DoneHa, type FastStartState } from './state';
import type { AppPhase, DemoFrame } from '@glassworks/kiln-core';
import fixture from './dashboard-demo.json';
import { FRAME_ID_PROP } from '../standard/ownInstall';
import { Session, type SessionDeps } from './session';

export const DEMOS = ['run', 'selftest', 'connect', 'connect-beta', 'connect-waiting', 'switch-on', 'switch-on-silent', 'switch-on-unreadable', 'switch-on-hears', 'switch-on-started', 'switch-on-passed', 'connect-found', 'wrong-device', 'same-panel', 'same-panel-unsure', 'needs-install', 'needs-install-app', 'ask-fastboot', 'ask-reconnect', 'install', 'install-loader', 'install-backup', 'install-saved', 'ask-adb', 'first-boot', 'app', 'app-update', 'app-installing', 'app-keyboard', 'wifi', 'wifi-new', 'wifi-fail', 'home-assistant', 'home-assistant-signed-in', 'dashboard', 'dashboard-many', 'shards', 'panes', 'panes-busy', 'panes-refused', 'radio', 'radio-refused', 'radio-next', 'radio-thread', 'radio-thread-old',
  'done', 'done-old-boot', 'done-launchers', 'done-kept-newer', 'done-not-added', 'done-sign-in', 'done-no-wifi', 'done-older-app', 'done-all', 'done-fast-checking', 'done-fast-yes', 'done-fast-no', 'done-fast-memory', 'done-fast-again', 'done-fast-unknown', 'undo', 'undo-many', 'undo-damaged', 'undo-earlier', 'undo-checking', 'undo-none', 'undo-wrong-backup', 'undo-changed', 'undo-locked', 'undo-refused', 'undo-refused-splash', 'undo-remove', 'undo-remove-factory', 'undo-removing', 'undo-fw-mismatch', 'undo-fw-mismatch-match', 'undo-kernel-other', 'undo-kernel-match', 'undo-kernel-unknown', 'undo-radio-restart', 'undo-radio-booting', 'undo-radio-wait', 'undo-radio-reinstall', 'undo-radio-flash', 'undo-radio-no-image', 'undo-apps-back', 'undo-in-recovery', 'undo-still-on', 'undo-reset-no-usb', 'undo-unreadable', 'undo-connect', 'restore', 'undo-done', 'undo-done-skipped', 'undo-done-disabled', 'undo-disabled', 'undo-launcher-unknown', 'undo-admin', 'error', 'error-written', 'error-loader', 'error-loader-put-back', 'error-loader-copy', 'error-in-android', 'error-no-answer', 'error-stopped-again', 'error-maskrom', 'error-maskrom-again', 'error-serial-nothing', 'error-serial-unreadable', 'error-serial-started', 'error-serial-passed', 'error-serial-held', 'error-serial-gone', 'error-denied', 'error-denied-written', 'error-undo-backup-refused', 'error-undo-wipe-refused', 'error-writes-refused', 'error-writes-stopped', 'error-undo-no-room', 'error-undo-other-request', 'error-undo-denied', 'error-pending-reset', 'error-pending-recovery', 'error-boot-mismatch', 'error-boot-interrupted',
  'error-no-recovery', 'error-secure-boot', 'error-not-this-panel', 'error-wrong-chip', 'error-wrong-chip-known', 'error-layout', 'error-usb-unreliable', 'error-download', 'error-release', 'error-no-release', 'error-not-started', 'error-not-started-again', 'error-adb-held',
  'ask-adb-empty', 'later', 'not-now', 'error-splash-logo', 'error-backup-verify', 'error-loader-unconfirmed',
  'error-backup-refused', 'error-nothing-picked', 'error-earlier', 'error-unknown', 'error-unknown-written'] as const;
export type Demo = (typeof DEMOS)[number];

/** What Done says of the fast start in its demos. */
const FAST: Partial<Record<Demo, FastStartState>> = {
  'done-fast-checking': { state: 'checking' }, 'done-fast-yes': { state: 'yes' }, 'done-fast-no': { state: 'no' },
  'done-all': { state: 'no' }, 'done-fast-memory': { state: 'no', why: 'memory' }, 'done-fast-again': { state: 'no', again: true }, 'done-fast-unknown': { state: 'unknown' },
};

/** What Done has left in Home Assistant in its demos: nothing, in the others. */
const HA_PAGE = 'http://homeassistant.local:8123/config/integrations';
const DONE_HA: Partial<Record<Demo, DoneHa>> = {
  'done-not-added': { left: 'add', signedIn: true, url: HA_PAGE }, 'done-all': { left: 'add', signedIn: true, url: HA_PAGE },
  'done-sign-in': { left: 'sign-in', signedIn: false }, 'done-no-wifi': { left: 'wifi', signedIn: false }, 'done-older-app': { signedIn: true, url: HA_PAGE },
};

/** A simulated backup's "5 files · 146 MiB", said as a real one's is (standard/session.ts describeBackup). */
const demoBackupInfo = (s: string) => {
  const [, count, size] = /^(\d+) files? · (.+)$/.exec(s) ?? [];
  return count && size ? t('done.backup.info', { count: Number(count), size }) : s;
};

const wait = (ms: number) => new Promise<void>((r) => setTimeout(r, ms));
const IP = '192.0.2.50';

/** Whether the simulated panel is on Wi-Fi: its app's setup state and Android's `dumpsys wifi` read it. */
/**
 * `radioOff`: Android's Wi-Fi is off (a fresh flash): its scans find nothing until `svc wifi enable`. `noLocation`: the app
 * has no location grant: its scans find nothing until `pm grant … ACCESS_FINE_LOCATION`.
 */
interface Net { online: boolean; radioOff?: boolean; noLocation?: boolean; /** the app's Home Assistant part, the same on every connection */ ha?: SetupState['ha'] }

/** `dumpsys wifi` on a panel on the made-up "Home Net", in Android 10's shape, the network added by `pkg`. */
const dumpsysWifi = (pkg: string) => [
  'mWifiInfo SSID: Home Net, BSSID: 02:00:00:00:00:01, Supplicant state: COMPLETED, RSSI: -48, Net ID: 0, score: 60',
  'Configured networks Begin ----',
  '* ID: 0 SSID: "Home Net" PROVIDER-NAME: null BSSID: null FQDN: null PRIO: 0 HIDDEN: false',
  ` cuid=10071 cname=${pkg} luid=10071`,
  'Configured networks End ----',
].join('\n');

/** What a simulated app's Panes step does: its cards, and `refuse`: Continue refused, saying why. */
export interface DemoPanes { cards: PaneCard[]; refuse?: string }

/**
 * The app's setup channel on a simulated panel. `radio`: the app reports one (a frame without one leaves it out).
 * `panes`: the app offers the Panes step (issue 621); without, it has none, as apps before it.
 */
function setupStream(net: Net, radio = true, panes?: DemoPanes, ha?: Partial<SetupState['ha']>, shards?: SetupState['shards']): ByteStream {
  let cb: (c: Uint8Array) => void = () => {};
  const state: SetupState = {
    shards,
    ip: net.online ? IP : undefined,
    ha: net.ha ??= { discovered: 'http://homeassistant.local:8123', url: '', signedIn: false, added: false, signinUrl: `http://${IP}:8099/signin`, ...ha },
    radio: {
      mode: 'off', status: 'Off: radio idle', helper: true, answered: false,
      options: [
        { id: 'off', label: 'Off', detail: 'The radio stays idle. Choose this if you don\'t use Zigbee or Thread here.' },
        { id: 'zigbee_tcp', label: 'Zigbee coordinator', detail: 'Home Assistant runs a Zigbee network (ZHA) on this panel\'s radio, over the network.' },
        { id: 'thread', label: 'Thread border router', detail: 'Runs a Thread network for Matter devices, through Home Assistant\'s OpenThread Border Router integration.' },
        { id: 'zigbee_router', label: 'Zigbee router (repeater)', detail: 'Joins the Zigbee network you already have.', repeater: true },
        { id: 'thread_router', label: 'Thread router (repeater)', detail: 'Joins the Thread network you already have.', repeater: true },
      ],
    },
  };
  if (!radio) delete (state as Partial<SetupState>).radio;
  if (panes) state.panes = panes.cards.map((c) => ({ ...c }));
  const send = (o: object, ms = 0) => setTimeout(() => cb(new TextEncoder().encode(`${JSON.stringify(o)}\n`)), ms);
  return {
    onData: (f) => { cb = f; },
    close: async () => {},
    write: async (data) => {
      for (const line of new TextDecoder().decode(data).split('\n').filter(Boolean)) {
        const m = JSON.parse(line) as { id: number; op: string; url?: string; dashboard?: string; engine?: SetupState['ha']['engine']; ids?: string[]; mode?: string; on?: string; off?: string };
        if (m.op === 'panes.change' && panes?.refuse) { send({ id: m.id, ok: false, error: panes.refuse }, 1200); continue; }
        if (m.op === 'panes.change') {
          const has = (ids: string | undefined, id: string) => !!ids?.split(',').includes(id);
          state.panes = state.panes?.map((c) => ({ ...c, on: has(m.on, c.id) || (c.on && !has(m.off, c.id)) }));
        }
        if (m.op === 'set_ha') { state.ha.url = m.url; setTimeout(() => { state.ha.signedIn = true; state.ha.added = true; send({ event: 'state', state }); }, 6000); }
        // Done's hand-off: by then the person has signed in and tapped Add this panel
        if (m.op === 'pairing.arm') Object.assign(state.ha, { url: state.ha.url || state.ha.discovered, signedIn: true, added: true });
        if (m.op === 'ha.set_dashboard' && m.dashboard) {
          state.ha.dashboard = m.dashboard;
          if (m.engine) state.ha.engine = m.engine;
        }
        if (m.op === 'shards.install') state.shards = state.shards?.filter((card) => !m.ids?.includes(card.id));
        if (m.op === 'radio.answer') state.radio.answered = true;
        if (m.op === 'set_radio') {
          state.radio.mode = m.mode!;
          state.radio.answered = true;
          state.radio.status = m.mode === 'off' ? 'Off: radio idle' : 'ok Zigbee coordinator (TCP): listening on :6638 (waiting for Home Assistant to connect over ESPHome)';
          state.radio.allowed = m.mode === 'off' ? undefined : '';
        }
        state.ip = net.online ? IP : undefined;
        send({ id: m.id, ok: true, state }, m.op === 'set_radio' || m.op === 'panes.change' || m.op === 'shards.install' ? 1500 : 200);
      }
    },
  };
}

/** A panel answering Improv Serial; `fail`: a wrong password. */
function improvStream(fail: boolean, net: Net): ByteStream {
  const reader = new PacketReader();
  let cb: (c: Uint8Array) => void = () => {};
  const send = (type: number, d: Uint8Array, ms = 0) => setTimeout(() => cb(packet(type, d)), ms);
  const result = (cmd: number, ss: string[], ms = 0) => {
    const b = strings(...ss);
    send(PacketType.RpcResult, Uint8Array.of(cmd, b.length, ...b), ms);
  };
  return {
    onData: (f) => { cb = f; },
    close: async () => {},
    write: async (data) => {
      for (const p of reader.push(data)) {
        const cmd = p.data[0];
        if (cmd === Rpc.RequestState) send(PacketType.State, Uint8Array.of(net.online ? ImprovState.Provisioned : ImprovState.Ready));
        if (cmd === Rpc.ScanWifi) {
          if (!net.radioOff && !net.noLocation) [['Home Net', '-48', 'YES'], ['Home Net 5G', '-62', 'YES'], ['Neighbours', '-74', 'YES'], ['Cafe Guest', '-83', 'NO']]
            .forEach((n, i) => result(Rpc.ScanWifi, n, 600 + i * 40));
          result(Rpc.ScanWifi, [], 800);
        }
        if (cmd === Rpc.WifiSettings) {
          void parseResult(p.data);
          send(PacketType.State, Uint8Array.of(ImprovState.Provisioning), 900);
          if (fail) send(PacketType.Error, Uint8Array.of(0x03), 4200);
          else { setTimeout(() => { net.online = true; }, 4200); send(PacketType.State, Uint8Array.of(ImprovState.Provisioned), 4200); result(Rpc.WifiSettings, [`http://${IP}:6053`], 4250); }
        }
      }
    },
  };
}

/**
 * `p` with Glassworks' setup channel and Improv answering, for any frame's simulated device after its app goes in.
 * `online`: on Wi-Fi already; `radio`: the app reports a radio; `wifiOff`: Android's Wi-Fi is off until `svc wifi enable`.
 */
export function withAppStreams(p: PanelShell, o: { online: boolean; wifiFails?: boolean; radio?: boolean; wifiOff?: boolean; noLocation?: boolean; panes?: DemoPanes }): PanelShell {
  const net: Net = { online: o.online, radioOff: o.wifiOff, noLocation: o.noLocation };
  return {
    run: async (cmd, signal) => {
      if (cmd === 'settings get global wifi_on') return { out: net.radioOff ? '0\n' : '1\n', code: 0 };
      if (cmd === 'svc wifi enable') { net.radioOff = false; return { out: '', code: 0 }; }
      if (/^pm grant \S+ android\.permission\.ACCESS_FINE_LOCATION$/.test(cmd)) { net.noLocation = false; return { out: '', code: 0 }; }
      const r = await p.run(cmd, signal);
      // Android 6's runtime permissions in `dumpsys package`, as the image path leaves them
      if (cmd.startsWith('dumpsys package ') && net.noLocation) return { ...r, out: `${r.out}    runtime permissions:\n      android.permission.ACCESS_FINE_LOCATION: granted=false, flags=[ ]\n` };
      return r;
    },
    push: (path, data, mode) => p.push(path, data, mode),
    ...(p.pull ? { pull: (path: string, x?: { signal?: AbortSignal; maxBytes?: number }) => p.pull!(path, x) } : {}),
    openStream: async (svc) => (svc === SETUP_SOCKET ? setupStream(net, o.radio ?? true, o.panes) : svc === IMPROV_SOCKET ? improvStream(!!o.wifiFails, net) : p.openStream!(svc)),
  };
}

/** `online`: on Wi-Fi already, as a device set up with its own apps is. */
/**
 * `app`: Glassworks' version on the device (`dumpsys package`), or null when it isn't installed. `current`: its
 * software is current, so it answers the frame's `sim.props`.
 */
export function simulatedPanel({ frame, sim }: DemoFrame, wifiFails = false, online = true, app: { name: string; code: number } | null = { name: '0.5.0', code: 500 }, current = true, panes?: DemoPanes, ha?: Partial<SetupState['ha']>, shards?: SetupState['shards']): PanelShell {
  const net: Net = { online };
  const pkg = frame.appId.package;
  const prop = (cmd: string) => (current ? sim.props[cmd.replace(/^getprop /, '')] : undefined);
  const out = (cmd: string) => cmd === 'getprop sys.boot_completed' || cmd.startsWith('grep -c') ? '1\n'
    : cmd.startsWith('getprop ') && prop(cmd) ? `${prop(cmd)}\n`
    : cmd === `getprop ${FRAME_ID_PROP}` && current && !frame.olderInstallProps?.some((p) => sim.props[p]) ? `${frame.id}\n` // one with the older image's has none
    : cmd === `pm path ${pkg}` && app ? `package:/data/app/${pkg}-1/base.apk\n`
    : cmd === `dumpsys package ${pkg}` && app ? `    versionCode=${app.code} minSdk=26 targetSdk=34\n    versionName=${app.name}\n`
    : cmd === 'dumpsys wifi' && net.online ? dumpsysWifi(pkg)
    : cmd.startsWith('ip -4') && net.online ? `3: wlan0    inet ${IP}/24 brd 192.0.2.255 scope global wlan0\n` : '';
  return {
    run: async (cmd) => ({ out: out(cmd), code: 0 }),
    push: async () => {},
    openStream: async (svc) => (svc === SETUP_SOCKET ? setupStream(net, true, panes, ha, shards) : improvStream(wifiFails, net)),
  };
}

/**
 * The smallest boot image the engine accepts: an AOSP v2 header and a raw cpio holding only its
 * trailer. Enough for isMagiskPatched() to say "not patched".
 */
export function demoBootImage(size = 1 << 20): Uint8Array {
  const img = new Uint8Array(size);
  const dv = new DataView(img.buffer);
  img.set(new TextEncoder().encode('ANDROID!'), 0);
  const name = new TextEncoder().encode('TRAILER!!!\0');
  const hex = (n: number) => n.toString(16).padStart(8, '0');
  const head = `070701${[0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0, name.length, 0].map(hex).join('')}`;
  const cpio = new Uint8Array(Math.ceil((110 + name.length) / 4) * 4);
  cpio.set(new TextEncoder().encode(head), 0);
  cpio.set(name, 110);
  dv.setUint32(16, cpio.length, true); // ramdisk size
  dv.setUint32(36, 4096, true); // page size
  dv.setUint32(40, 2, true); // header version
  dv.setUint32(1644, 1660, true); // header size
  img.set(cpio, 4096);
  return img;
}

/**
 * U-Boot's fastboot on the simulated panel: the recipe's partitions, scaled down so the demo is quick. `backup`: the
 * partitions as this backup has them, for a frame whose Undo compares the two before it writes.
 */
function fakeFastboot(parts: readonly string[], backup: readonly BackupFile[] = []): Fastboot {
  const sizes = new Map<string, number>(parts.map((p) => [p, p === 'boot' ? 1 << 20 : 256 << 10]));
  const data = new Map<string, Uint8Array>([['boot', demoBootImage()]]);
  for (const f of backup) { sizes.set(f.part, f.data.length); data.set(f.part, f.data); }
  const chunked = async (n: number, on?: (d: number, t: number) => void) => {
    for (let i = 1; i <= 8; i++) { await wait(60); on?.((n * i) / 8, n); }
  };
  const fb = {
    log: (_: string) => {},
    getvar: async () => 'sunxi',
    partitionSize: async (p: string) => sizes.get(p) ?? 0,
    readPartition: async (p: string, on?: (d: number, t: number) => void) => {
      const n = sizes.get(p)!;
      await chunked(n, on);
      return data.get(p) ?? new Uint8Array(n);
    },
    flashVerified: async (p: string, d: Uint8Array, on?: (ph: 'write' | 'verify', done: number, t: number) => void) => {
      await chunked(d.length, (x, t) => on?.('write', x, t));
      await chunked(d.length, (x, t) => on?.('verify', x, t));
      data.set(p, d);
    },
    readStorage: async () => { await wait(200); return new Uint8Array(4096).fill(1); },
    eraseStorage: async () => { await wait(400); },
    reboot: async () => {},
  };
  return fb as unknown as Fastboot;
}

/** Synthetic local handoff fixture. A demo never opens the real backup database or a USB device. */
export function reportDemoBoot() {
  const image = new Uint8Array(8192);
  const words = new DataView(image.buffer);
  const text = (offset: number, value: string) => { image.set(new TextEncoder().encode(value), offset); };
  text(0, 'ANDROID!');
  words.setUint32(36, 2048, true);
  words.setUint32(40, 2, true);
  words.setUint32(24, 1536, true);
  words.setUint32(1648, 64, true);
  text(2048, 'RSCE');
  image.set([1, 1, 1], 2056);
  words.setUint32(2060, 1, true);
  text(2560, 'ENTRlogo.bmp');
  words.setUint32(2820, 2, true);
  words.setUint32(2824, 1, true);
  image.set([0xd0, 0x0d, 0xfe, 0xed], 4096);
  image.copyWithin(6144, 4096, 4160);
  return image;
}

/** A session on the simulated panel. */
export function demoSession(d: DemoFrame, which: Demo): Session {
  const { frame, sim } = d;
  const parts = frame.recipe.backup.parts;
  const saved: { meta: BackupMeta; files: BackupFile[] }[] = [];
  // run and the app's first-install states start without Glassworks on the panel; radio-thread-old has 0.4.3
  const app = ['run', 'app', 'app-installing', 'app-keyboard'].includes(which) ? null
    : which === 'radio-thread-old' ? { name: '0.4.3', code: 403 } : { name: '0.5.0', code: 500 };
  // the Panes mockup (issue 621, for approval): an app that offers the step; every other state's app has none, as today's
  const panes = which.startsWith('panes') ? { cards: sim.panes ?? [], refuse: which === 'panes-refused' ? 'Voice couldn\'t open the microphone. Try again, or leave Voice off.' : undefined } : undefined;
  const picker = which === 'dashboard' || which === 'dashboard-many' || which === 'shards';
  const shards = picker ? fixture.shards : undefined;
  const ha: Partial<SetupState['ha']> | undefined = picker ? {
    url: 'http://homeassistant.local:8123', signedIn: true, dashboard: fixture.dashboards[0], engine: 'vitro',
    dashboards: which === 'dashboard-many' ? [...fixture.dashboards, ...fixture.more] : fixture.dashboards,
    compatibility: fixture.compatibility,
    previews: fixture.previews as unknown as SetupState['ha']['previews'],
  } : which === 'home-assistant-signed-in'
    ? { url: 'http://homeassistant.local:8123', signedIn: true, dashboards: ['Default', 'Tablet', 'Energy'], dashboard: 'Default' }
    : undefined;
  const panel = simulatedPanel(d, which === 'wifi-fail', which !== 'wifi-fail' && which !== 'wifi-new', app, true, panes, ha, shards);
  const connectedPanel = async () => which === 'run' && sim.android
    ? withAppStreams(await sim.android(), { online: true, radio: false })
    : panel;
  let adbAllowed = which !== 'run'; // the static states start on an installed panel
  const demoVbmeta = (flags: number): Uint8Array => {
    const v = new Uint8Array(4096);
    v.set(new TextEncoder().encode('AVB0'), 0);
    v[256] = 0x20;
    return flags ? withVbmetaFlags(v, flags) : v;
  };
  const makeDemoMeta = (suffix: string, created: string, firmware?: string, seed = 1, partSeeds?: Record<string, number>): BackupMeta => ({
    id: `${frame.recipe.backup.idPrefix}-${suffix}`,
    created,
    ...(firmware ? { firmware } : {}),
    bootWasPatched: false,
    files: parts.map((part, idx) => {
      const s = partSeeds?.[part] ?? seed;
      return { part, size: 4096, sha256: `${s.toString(16).padStart(2, '0')}${idx.toString(16).padStart(2, '0')}`.repeat(16) };
    }),
  });
  const demoBackups: BackupMeta[] = which === 'undo-many' || which === 'undo-kernel-match'
    ? [
        makeDemoMeta('20261220-164500', '2026-12-20T16:45:00Z', '4.6.20', 3),
        makeDemoMeta('20261128-113000', '2026-11-28T11:30:00Z', '4.5.80', 2),
        makeDemoMeta('20261112-090000', '2026-11-12T09:00:00Z', undefined, 1),
      ]
    : which === 'undo-damaged'
      ? [
          makeDemoMeta('20261220-164500', '2026-12-20T16:45:00Z', '4.6.20', 3),
          makeDemoMeta('20261112-090000', '2026-11-12T09:00:00Z', '4.5.80', 1),
        ]
      : which === 'undo-earlier'
        ? [
            makeDemoMeta('20261220-164500', '2026-12-20T16:45:00Z', '4.6.20', 2, { vbmeta: 3 }),
            makeDemoMeta('20261220-164000', '2026-12-20T16:40:00Z', '4.6.20', 2, { vbmeta: 2 }),
            makeDemoMeta('20261112-090000', '2026-11-12T09:00:00Z', '4.5.80', 1),
          ]
        : (which.startsWith('undo') && which !== 'undo-none' && which !== 'undo-wrong-backup' && which !== 'undo-changed') || which === 'error-pending-reset'
          ? [makeDemoMeta('20261112-090000', '2026-11-12T09:00:00Z', undefined, 1)]
          : [];
  const demoFilesFor = (meta: BackupMeta): BackupFile[] => (
    saved.find((s) => s.meta.id === meta.id)?.files ?? parts.map((part) => {
      const data = part === 'boot' || part === 'boot_b'
        ? demoBootImage(64 << 10)
        : part === 'vbmeta' && which === 'undo-earlier'
          ? demoVbmeta(meta.id === demoBackups[0]?.id ? 3 : 0)
          : new Uint8Array(4096);
      const entry = meta.files.find((f) => f.part === part);
      return { part, data, sha256: entry?.sha256 ?? '', crc: 0 };
    })
  );
  let copyDeleted = false;
  const deps: SessionDeps = {
    // its made-up boot images hold no kernel to compare
    recipe: { ...sim.recipe, backup: { ...sim.recipe.backup, kernelLine: undefined } },
    frame,
    simulated: true,
    ...((which === 'error-loader-put-back' || which === 'error-splash-logo') ? {
      demoEvidence: { kind: which === 'error-loader-put-back' ? 'temporary' : 'verified', read: async () => reportDemoBoot() },
    } : {}),
    sleep: (ms) => wait(Math.min(ms, 800)),
    // error-written: "Try again", then Connect, is a picker closed with nothing picked
    requestFel: async () => {
      if (which === 'error-written') throw new DOMException('No device selected.', 'NotFoundError');
      return { log: () => {} } as unknown as FelDevice;
    },
    ...(sim.versionCheck ? { requestReader: sim.versionCheck.requestReader, versionPatch: sim.versionCheck.patch } : {}),
    asset: async () => new Uint8Array(16),
    hasAsset: async () => false,
    backups: {
      save: async (meta, files) => { saved.push({ meta, files }); },
      list: async () => [...saved.map((s) => s.meta), ...demoBackups],
      storageCopies: async () => (sim.recipe.backup.erasesStorage && !copyDeleted && (which === 'undo-done' || saved.some((s) => s.meta.checkpoint))
        ? [{ id: `${sim.recipe.backup.idPrefix}-before-undo-20261230-101500`, created: '2026-12-30T10:15:00.000Z', checkpoint: true, bootWasPatched: false, files: [{ part: STORAGE_COPY, size: 4 << 20, sha256: '' }] }]
        : []),
      deleteStorageCopies: async () => { copyDeleted = true; },
      original: async () => [...saved].reverse().find((s) => !s.meta.checkpoint && !s.meta.bootWasPatched)?.meta ?? demoBackups[0],
      files: async (meta) => {
        if (which === 'undo-unreadable') throw new DOMException('The operation failed for reasons unrelated to the database itself.', 'UnknownError');
        if (which === 'undo-damaged' && meta.id === demoBackups[0]?.id) {
          throw new BackupIntegrityError('damaged');
        }
        return demoFilesFor(meta);
      },
      file: async (meta, part) => (await deps.backups.files(meta)).find((f) => f.part === part),
    },
    loadKey: async () => ({ publicKey: 'QAAAAdemo kiln@demo' }) as never,
    devices: {
      knownFastboot: async () => undefined,
      requestFastboot: sim.requestInstaller ?? (async () => fakeFastboot(parts, sim.recipe.backup.erasesStorage && which.startsWith('undo') && demoBackups[0] ? demoFilesFor(demoBackups[0]) : [])),
      knownAdb: async () => (adbAllowed ? connectedPanel() : undefined),
      requestAdb: async () => { adbAllowed = true; return connectedPanel(); },
    },
    openTab: () => null,
    confirm: () => true,
    download: () => {},
  };
  return new Session(deps);
}

/** Jumps a fresh demo session to one state. `run` starts the live flow from Connect. */
export async function enterDemo(session: Session, d: DemoFrame, which: Demo): Promise<void> {
  const { dispatch } = session.store;
  const { frame, sim } = d;
  const plan = frame.recipe.backup;
  /** what the real check says of `files` against `p`, worded as the give-back shows it */
  const refused = async (p: typeof plan, files: Map<string, Uint8Array>) => {
    const why = await checkRestorable(p, files).then(() => '', (e: Error) => e.message);
    dispatch({ type: 'undo', patch: { depth: 'keep', note: { kind: 'err', title: t('explain.backupRefused.title'), sub: t('undo.check.body', { reason: backupReason(why) }, ['reason']), link: { href: frame.help.undo, text: t('undo.check.guide') } } } });
  };
  const never = new AbortController().signal;
  const progress = (overall: number, phase: 'boot' | 'backup' | 'patch' | 'flash' | 'verify', title: string, sub: string) =>
    dispatch({ type: 'progress', p: { overall, phase, phasePct: 0, title, sub } });
  const install = () => {
    dispatch({ type: 'start', flow: 'install', now: Date.now() - 95_000 });
    progress(0.05, 'boot', 'Waiting for the panel to reconnect', '');
  };
  switch (which) {
    case 'run':
    case 'connect':
      return;
    case 'connect-beta':
      dispatch({ type: 'release-beta', beta: true });
      return;
    case 'connect-waiting':
      dispatch({ type: 'busy', busy: 'connect' });
      return;
    case 'switch-on': // a serial console: the device has to be switched on now, and what Kiln hears of it
    case 'switch-on-silent': // ...nothing for a while
    case 'switch-on-unreadable':
    case 'switch-on-hears':
    case 'switch-on-started':
    case 'switch-on-passed':
      if (!frame.recovery.uart) return;
      dispatch({ type: 'start', flow: 'install', now: Date.now() - (which === 'switch-on-silent' ? 40_000 : 2000) });
      progress(0.005, 'boot', t('connect.checking.step'), '');
      dispatch({ type: 'heard', heard: SWITCH_ON[which] });
      return;
    case 'connect-found':
      dispatch({ type: 'start', flow: 'install', now: Date.now() });
      progress(0.01, 'boot', t('wizard.firing.start'), '');
      return;
    case 'needs-install': // set-up on a panel the install never ran on
    case 'needs-install-app': // only our app is on it
      dispatch({ type: 'go', screen: 'setup', flow: 'install' });
      dispatch({ type: 'needs-install', app: which === 'needs-install-app' });
      return;
    case 'same-panel': // Try again found another panel of this model
    case 'same-panel-unsure': // one that Kiln can't tell from the first
      dispatch({ type: 'go', screen: 'setup', flow: 'install' });
      dispatch({ type: 'same-panel', ask: which === 'same-panel' ? 'other' : 'unsure' });
      return;
    case 'wrong-device': {
      const other = FRAMES.find((f) => f.id !== frame.id && f.kind === 'full' && kilnRoute(f))
        ?? FRAMES.find((f) => f.id !== frame.id && kilnRoute(f));
      const route = other && kilnRoute(other);
      if (other && route) {
        dispatch({ type: 'wrong-frame', detected: { id: other.id, name: other.name, route, hasGlassworks: false } });
      }
      return;
    }
    case 'selftest':
      return selfTest(session);
    case 'ask-reconnect': // picking nothing, Not now and Escape end it, as in an install
      install();
      void session.asks.open('reconnect', () => Promise.reject(new DOMException('No device selected.', 'NotFoundError')), never)
        .catch((e: unknown) => { dispatch({ type: 'fail', failure: explain(e, 2, 'none') }); });
      return;
    case 'ask-fastboot':
      install();
      void session.asks.open('fastboot', () => new Promise(() => {}), never);
      return;
    case 'install-loader':
      dispatch({ type: 'start', flow: 'install', now: Date.now() - 8_000 });
      progress(0.02, 'flash', t('wizard.firing.startTemporary'), '');
      return;
    case 'install-backup':
      dispatch({ type: 'start', flow: 'install', now: Date.now() - 18_000 });
      if (frame.recipe.fel.writes) progress(0.02, 'flash', t('wizard.firing.startTemporary'), '');
      progress(0.07, 'backup', t('wizard.firing.backUp'), '');
      return;
    case 'error-loader':
      dispatch({ type: 'start', flow: 'install', now: Date.now() - 18_000 });
      if (frame.recipe.fel.writes) progress(0.02, 'flash', t('wizard.firing.startTemporary'), '');
      progress(0.07, 'backup', t('wizard.firing.backUp'), '');
      dispatch({ type: 'fail', failure: explain(new Error('transfer error'), 2, 'maybe') });
      return;
    case 'error-loader-put-back':
      // The reads matched, but inspecting the image stopped before a backup was saved for Undo.
      dispatch({ type: 'start', flow: 'install', now: Date.now() - 30_000 });
      if (frame.recipe.fel.writes) progress(0.02, 'flash', t('wizard.firing.startTemporary'), '');
      progress(0.55, 'backup', t('wizard.firing.backUp'), '');
      dispatch({ type: 'log', line: '10:14:52 boot read twice, hashes match' });
      dispatch({ type: 'log', line: `10:14:55 ${t('diagnosis.check.bootInspect')}` });
      dispatch({ type: 'log', line: `10:15:00 ${LOADER_PUT_BACK}` });
      dispatch({ type: 'fail', failure: {
        ...explain(new BootImageRefused(t('diagnosis.check.bootTail'),
          { kind: 'bootTail', version: 2, pageSize: 2048, region: 'afterBlocks' }), 2, 'putBack', false, undefined, 1, { check: 'bootInspect', loader: 'restored' }),
        backup: {
          name: `${plan.idPrefix}-diagnostic-20261215-101500.zip`, diagnostic: true,
          info: t('done.backup.dumpInfo', { count: plan.parts.length, size: fmtSize(100 * 1024 * 1024) }),
          hint: t('done.backup.dumpHint'),
        },
      } });
      return;
    case 'install':
    case 'install-saved':
      install();
      for (const [i, part] of plan.parts.entries()) {
        dispatch({ type: 'partition', part, state: 'done', info: { size: part === 'boot' ? 32 << 20 : 1 << 20, sha256: `${(0x3a7f + i * 977).toString(16)}…${(0x91c2 - i * 313).toString(16)}` } });
      }
      for (const l of sim.installLog) {
        dispatch({ type: 'log', line: `10:15:00 ${l}` });
      }
      dispatch({ type: 'backup', backup: { id: `${plan.idPrefix}-20261112-101500`, created: '', bootWasPatched: false, files: plan.parts.map((part) => ({ part, size: part === 'boot' ? 32 << 20 : 1 << 20, sha256: '' })) } });
      progress(0.68, 'flash', 'Writing the new software', 'Writing boot');
      return;
    case 'ask-adb':
    case 'ask-adb-empty': // the browser's list closed without the panel in it
    case 'later': // the person left the rest for later
      dispatch({ type: 'setup', setup: firstStart(frame) });
      // the sheet's Finish later, as the session ends the install's ask (Session waitForPanel)
      session.asks.open('adb', () => (which === 'ask-adb-empty' ? Promise.reject(new Error('no panel selected')) : new Promise(() => {})), never)
        .catch(() => { dispatch({ type: 'setup', setup: { phase: 'later', written: true } }); });
      if (which === 'ask-adb-empty') void session.asks.click();
      if (which === 'later') session.asks.finishLater();
      return;
    case 'not-now': // set-up opened later, and left again
      dispatch({ type: 'setup', setup: { phase: 'later' } });
      return;
    case 'first-boot': // picked: waiting for the panel's first start
      dispatch({ type: 'setup', setup: firstStart(frame) });
      return;
    case 'app': // a first install: the panel has no Glassworks yet
    case 'app-update': // Glassworks is on the panel: installing replaces it
      await session.route('resume');
      return;
    case 'app-installing': // Android installing and optimising the app
    case 'app-keyboard': // the next APK: the on-screen keyboard
      await session.route('resume');
      dispatch({ type: 'setup', setup: { phase: 'settings', update: false, chosen: { clock24: true, keyboard: true }, installing: [
        { step: 'apk', apk: 'kiosk', stage: 'copy' }, { step: 'apk', apk: 'kiosk', stage: 'install' },
        ...(which === 'app-keyboard' ? [{ step: 'home' }, { step: 'apk', apk: 'keyboard', stage: 'install' }] as AppPhase[] : []),
      ] } });
      return;
    case 'wifi': // the panel is on Wi-Fi already
    case 'wifi-new': // it isn't: the networks it can see
    case 'wifi-fail':
      await session.route('wifi');
      return;
    case 'home-assistant':
    case 'dashboard':
    case 'dashboard-many':
    case 'home-assistant-signed-in':
      await session.route('home-assistant');
      return;
    case 'shards':
      await session.route('shards');
      return;
    case 'panes': // the Panes step (issue 621): a switch per pane the app offers
    case 'panes-refused': // Continue, and a pane couldn't apply its switch (click Continue)
      await session.route('panes');
      return;
    case 'panes-busy': // Continue pressed: the app applies the switches
      await session.route('panes');
      void session.click('panes', () => session.applyPanes({ sendspin: true }));
      return;
    case 'radio':
      await session.route('radio');
      return;
    case 'radio-refused': { // a mode the panel couldn't take
      await session.route('radio');
      const { setup } = session.store.state;
      if (setup.phase !== 'radio') return;
      const error = 'error Zigbee coordinator (TCP): cpcd socket missing';
      session.store.dispatch({ type: 'setup', setup: { ...setup, radio: { ...setup.radio, mode: 'zigbee_tcp', answered: true, status: error }, error, failed: 'zigbee_tcp' } });
      return;
    }
    case 'radio-next':
      await session.route('radio');
      await session.applyRadio('zigbee_tcp');
      return;
    case 'radio-thread': // a Thread router, on a Glassworks that gets the network from Home Assistant
    case 'radio-thread-old': // the same on 0.4.3, which can't
      await session.route('radio');
      await session.applyRadio('thread_router');
      return;
    case 'done':
    case 'done-kept-newer': // a newer app was on the panel already
    case 'done-launchers': // another kiosk app was on the panel before
    case 'done-not-added': // what is left in Home Assistant, as the app says it: signed in, but nobody added the panel
    case 'done-sign-in':
    case 'done-no-wifi':
    case 'done-older-app': // it doesn't say whether Home Assistant has the panel
    case 'done-all': // everything the page can say at once
    case 'done-fast-checking': // whether Android prepared the app for a fast start (issue 4769): not known yet, then each answer
    case 'done-fast-yes':
    case 'done-fast-no':
    case 'done-fast-memory':
    case 'done-fast-again':
    case 'done-fast-unknown':
    case 'done-old-boot': { // set up on a panel whose boot image is from before the root update service
      const updates = (await frame.updates(simulatedPanel(d, false, true, undefined, which !== 'done-old-boot' && which !== 'done-all'))).state;
      dispatch({ type: 'done', done: {
        title: t('done.title'), ha: DONE_HA[which] ?? { added: true, signedIn: true },
        backup: { name: `${plan.idPrefix}-20261112-101500.zip`, info: demoBackupInfo(sim.backupInfo), hint: t('backup.demoHint'), ...(which === 'done-all' ? { modified: true as const } : {}) },
        ...(which === 'done-no-wifi' ? {} : { managePage: `http://${IP}:8099/` }),
        updates: frame.silent[updates], updatesState: updates,
        ...(which === 'done-launchers' || which === 'done-all' ? { otherLaunchers: ['com.example.kiosk'] } : {}),
        ...(which === 'done-kept-newer' || which === 'done-all' ? { keptNewer: '1.4.0' } : {}),
        fastStart: FAST[which] ?? { state: 'yes' },
      } });
      return;
    }
    case 'undo':
    case 'undo-many':
    case 'undo-damaged':
    case 'undo-earlier':
    case 'undo-none':
      await session.openUndo();
      return;
    case 'undo-wrong-backup': {
      await session.openUndo();
      const otherPrefix = Object.keys(BACKUP_PREFIXES).find((p) => p !== plan.idPrefix) ?? 'other-backup';
      const part = await backupFile('boot', new Uint8Array(16));
      const zip = backupZip({ id: `${otherPrefix}-20261112-090000`, created: '', bootWasPatched: false, files: [{ part: part.part, size: part.data.length, sha256: part.sha256 }] }, [part]);
      const buf = typeof zip.arrayBuffer === 'function'
        ? await zip.arrayBuffer()
        : await new Promise<ArrayBuffer>((resolve, reject) => {
            const fr = new FileReader();
            fr.onload = () => { resolve(fr.result as ArrayBuffer); };
            fr.onerror = () => { reject(new Error('Failed to read the demo backup', { cause: fr.error })); };
            fr.readAsArrayBuffer(zip);
          });
      const file = new File([buf], `${otherPrefix}-20261112-090000.zip`);
      if (typeof file.arrayBuffer !== 'function') Object.assign(file, { arrayBuffer: async () => buf });
      await session.undoFromFile(file);
      return;
    }
    case 'undo-checking':
      dispatch({ type: 'go', screen: 'undo', flow: 'undo' });
      dispatch({ type: 'undo', patch: { ready: false, checking: true } });
      return;
    case 'undo-changed':
      dispatch({ type: 'changed', by: 'written' });
      await session.openUndo();
      return;
    case 'undo-locked': // Backup after Remove Glassworks stopped partway: apps changed, appsBack false, backup still selectable
      await session.openUndo();
      dispatch({ type: 'changed', by: 'apps' });
      dispatch({ type: 'undo', patch: { depth: 'keep', tried: true, appsBack: false } });
      return;
    case 'undo-refused': // what Backup shows for a backup undo can't restore: one with only boot
      await session.openUndo();
      await refused(plan, new Map([['boot', new Uint8Array(16)]]));
      return;
    case 'undo-remove': // step 2 (Remove Glassworks) with "Keep your settings"
      await session.openUndo();
      dispatch({ type: 'undo', patch: { depth: 'keep' } });
      dispatch({ type: 'go', screen: 'undo-remove', flow: 'undo' });
      return;
    case 'undo-remove-factory': // step 2 (Remove Glassworks) with "Reset to factory settings" (offers Skip)
      await session.openUndo();
      dispatch({ type: 'undo', patch: { depth: 'factory' } });
      dispatch({ type: 'go', screen: 'undo-remove', flow: 'undo' });
      return;
    case 'undo-removing': // step 2 while removing Glassworks over USB
      await session.openUndo();
      dispatch({ type: 'undo', patch: { depth: 'keep', note: { kind: 'busy', title: frame.undo.giveBack.giving, sub: `Removing ${frame.app} and turning the original apps back on…` } } });
      dispatch({ type: 'go', screen: 'undo-remove', flow: 'undo' });
      return;
    case 'undo-fw-mismatch': // step 2: ADB version mismatch with no matching saved backup
      await session.openUndo();
      dispatch({
        type: 'undo',
        patch: {
          depth: 'keep',
          firmwareMismatch: { panel: '4.7.0', backup: '4.5.80' },
          note: { kind: 'err', title: t('undo.fwMismatch.title'), sub: t('undo.fwMismatch.body', { backup: '4.5.80', panel: '4.7.0' }) },
        },
      });
      dispatch({ type: 'go', screen: 'undo-remove', flow: 'undo' });
      return;
    case 'undo-fw-mismatch-match': // step 2: ADB version mismatch with a matching saved backup available
      await session.openUndo();
      dispatch({
        type: 'undo',
        patch: {
          depth: 'keep',
          firmwareMismatch: { panel: '4.6.20', backup: '4.5.80', matchingId: `${plan.idPrefix}-20261220-164500` },
          note: { kind: 'err', title: t('undo.fwMismatch.title'), sub: t('undo.fwMismatch.matchBody', { backup: '4.5.80', panel: '4.6.20' }) },
        },
      });
      dispatch({ type: 'go', screen: 'undo-remove', flow: 'undo' });
      return;
    case 'undo-kernel-other': // step 2: the backup holds another kernel than the panel runs, and no saved one fits
    case 'undo-kernel-match': { // ...and a saved one does
      await session.openUndo();
      const fits = which === 'undo-kernel-match' ? session.store.state.undo.browserBackups?.at(0)?.id : undefined;
      dispatch({
        type: 'undo',
        patch: {
          depth: 'keep',
          firmwareMismatch: { kernel: true, ...(fits ? { matchingId: fits } : {}) },
          note: { kind: 'err', title: t('undo.fwMismatch.title'), sub: fits ? t('undo.fwMismatch.kernelMatchBody', { date: fits }) : t('undo.fwMismatch.kernelBody'), ...(fits ? { fits } : {}) },
        },
      });
      dispatch({ type: 'go', screen: 'undo-remove', flow: 'undo' });
      return;
    }
    case 'undo-kernel-unknown': // step 2: nothing says whether the backup fits, so Kiln asks first
      await session.openUndo();
      dispatch({
        type: 'undo',
        patch: {
          depth: 'keep', firmwareMismatch: { unknown: true },
          note: { kind: 'err', title: t('explain.bootUnreadable.title'), sub: t('undo.fwMismatch.unknownBody') },
        },
      });
      dispatch({ type: 'go', screen: 'undo-remove', flow: 'undo' });
      return;
    case 'undo-radio-restart': // step 2: the agent stopped trying to put the radio's firmware back
    case 'undo-radio-booting': // ...the panel hasn't finished starting
    case 'undo-radio-wait': // ...the agent may be writing it
    case 'undo-radio-flash': // ...the request couldn't be handed over
    case 'undo-radio-no-image': // ...the panel has no image to go back with
    case 'undo-radio-reinstall': { // ...there is no agent
      await session.openUndo();
      const note = {
        'undo-radio-restart': { title: t('undo.radioRestart.title'), sub: t('undo.radioRestart.body') },
        'undo-radio-booting': { title: t('undo.radioBooting.title'), sub: t('undo.radioBooting.body') },
        'undo-radio-wait': { title: t('undo.radioWait.title'), sub: t('undo.radioWait.body') },
        'undo-radio-no-image': { title: t('undo.radioNoImage.title'), sub: t('undo.radioNoImage.body') },
        'undo-radio-flash': { title: t('undo.radioFlash.title'), sub: t('undo.radioFlash.body') },
        'undo-radio-reinstall': { title: t('undo.radioReinstall.title'), sub: t('undo.radioReinstall.body') },
      }[which];
      dispatch({ type: 'undo', patch: { depth: 'keep', giveBackStarted: true, tried: which === 'undo-radio-no-image', note: { kind: 'err', ...note }, ...(which === 'undo-radio-wait' ? { radioHold: { until: Date.now() + RADIO_HOLD_MS, wait: true } } : {}) } });
      dispatch({ type: 'go', screen: 'undo-remove', flow: 'undo' });
      return;
    }
    case 'error-boot-mismatch':
      await session.openUndo();
      dispatch({ type: 'start', flow: 'undo', now: Date.now() - 8000 });
      dispatch({ type: 'fail', failure: explain(new BootMismatchError(['kernel'], 'a different kernel', '00'.repeat(32)), 3, 'putBack', false, undefined, 2) });
      return;
    case 'error-boot-interrupted':
      await session.openUndo();
      dispatch({ type: 'changed', by: 'written' });
      dispatch({ type: 'start', flow: 'undo', now: Date.now() - 8000 });
      dispatch({
        type: 'fail',
        failure: explain(new BootMismatchError(['kernel'], 'a different kernel', '00'.repeat(32), true, false, true), 3, 'kept', false, 'written', 2),
      });
      return;
    case 'undo-disabled':
    case 'undo-launcher-unknown':
    case 'undo-in-recovery':
    case 'undo-apps-back': // step 3 (Recovery) right after Glassworks is removed
      await session.openUndo();
      dispatch({ type: 'changed', by: 'apps' });
      dispatch({ type: 'undo', patch: { depth: 'keep', appsBack: true, tried: true,
        ...(which === 'undo-in-recovery' ? { inRecovery: true } : {}),
        removal: frame.undoLauncher ? removalNote({ app: which === 'undo-disabled' ? 'disabled' : 'removed', launcher: which === 'undo-launcher-unknown' ? 'unconfirmed' : 'enabled', note: '' }, frame) : undefined,
        note: { kind: 'ok', title: frame.undo.giveBack.back, sub: 'Glassworks is removed.' } } });
      dispatch({ type: 'go', screen: 'connect', flow: 'undo' });
      return;
    case 'undo-admin':
    case 'undo-still-on': { // step 2: the maker's apps are back on, but Android would not remove or disable Glassworks
      await session.openUndo();
      if (frame.undoLauncher) {
        const note = removalNote({ app: 'running', adminRetained: which === 'undo-admin', launcher: 'not-tried', note: '' }, frame);
        dispatch({ type: 'changed', by: 'apps' });
        dispatch({ type: 'undo', patch: { depth: 'keep', tried: true, giveBackStarted: true, note } });
        dispatch({ type: 'go', screen: 'undo-remove', flow: 'undo' });
        return;
      }
      const or = undoCanFactoryReset(frame) ? ', or switch to a factory reset' : '';
      dispatch({ type: 'changed', by: 'apps' });
      dispatch({ type: 'undo', patch: { depth: 'keep', tried: true, note: { kind: 'err', title: frame.undo.giveBack.stillOn, sub: `Android would not turn Glassworks off. It is still installed, so the panel may start it again or ask which home screen to use. Try again${or}.` } } });
      dispatch({ type: 'go', screen: 'undo-remove', flow: 'undo' });
      return;
    }
    case 'undo-reset-no-usb': // step 2 in factory mode when no panel was picked: try again or continue to recovery mode
      await session.openUndo();
      dispatch({ type: 'undo', patch: { depth: 'factory', tried: true, note: { kind: 'ok', title: t('undo.unreachable.title'), sub: t('undo.unreachable.wipes', { reason: t('undo.noPanelPicked'), app: frame.app }, ['reason']) } } });
      dispatch({ type: 'go', screen: 'undo-remove', flow: 'undo' });
      return;
    case 'undo-unreadable': // this browser has a backup, but IndexedDB fails to read it
      await session.openUndo();
      return;
    case 'undo-refused-splash': { // the same for a backup whose first own part (a splash, issue 106) is already ours
      await session.openUndo();
      const [part, ours] = Object.entries(plan.ours ?? {})[0]!;
      const theirs = { ...plan, isPatched: async () => false, ours: { [part]: { ...ours, is: async () => true } } };
      await refused(theirs, new Map(plan.restore.map((p) => [p, new Uint8Array(16)])));
      return;
    }
    case 'undo-connect': // step 3 (Recovery) after skipping step 2 in factory mode
      await session.openUndo();
      dispatch({ type: 'undo', patch: { depth: 'factory', tried: true, skipped: true } });
      dispatch({ type: 'go', screen: 'connect', flow: 'undo' });
      return;
    case 'restore':
      dispatch({ type: 'start', flow: 'undo', now: Date.now() - 40_000 });
      progress(0.45, 'flash', 'Restoring original software', 'Writing boot');
      return;
    case 'undo-done-disabled':
    case 'undo-done-skipped':
    case 'undo-done':
      if (which === 'undo-done-skipped') dispatch({ type: 'undo', patch: { skipped: true, tried: true } });
      else if (frame.undoLauncher) dispatch({ type: 'undo', patch: { appsBack: true, tried: true, removal: removalNote(which === 'undo-done-disabled'
        ? { app: 'disabled', launcher: 'unconfirmed', note: '' } : { app: 'removed', launcher: 'enabled', note: '' }, frame) } });
      else dispatch({ type: 'undo', patch: { appsBack: true, tried: true } });
      dispatch({ type: 'start', flow: 'undo', now: Date.now() });
      dispatch({ type: 'done', done: undoDone(session.store.state.undo, frame) });
      return;
    case 'error':
      install();
      dispatch({ type: 'fail', failure: explain(new Error('transfer error: the device was disconnected'), 2, 'none') });
      return;
    case 'error-undo-backup-refused':
      dispatch({ type: 'start', flow: 'undo', now: Date.now() - 8000 });
      progress(0.02, 'flash', t('wizard.firing.startTemporary'), '');
      dispatch({ type: 'fail', failure: explain(new BackupRefused('this backup has no super partition'), 3, 'maybe', false, undefined, 2) });
      return;
    case 'error-undo-wipe-refused':
      dispatch({ type: 'undo', patch: { depth: 'factory', tried: true, skipped: true } });
      dispatch({ type: 'start', flow: 'undo', now: Date.now() - 8000 });
      dispatch({ type: 'fail', failure: explain(new WipeRefused('boot-recovery'), 3, 'none', false, undefined, 2) });
      return;
    case 'error-undo-no-room':
      dispatch({ type: 'start', flow: 'undo', now: Date.now() - 8000 });
      dispatch({ type: 'fail', failure: explain(new StorageNotErased('this browser couldn\'t keep a copy of the app storage first: QuotaExceededError', false, 'copy'), 3, 'none', false, undefined, 2) });
      return;
    case 'error-writes-refused':
      install();
      dispatch({ type: 'fail', failure: explain(new WritesRefused('check-install: userdata'), 2, 'none') });
      return;
    case 'error-writes-stopped':
      install();
      dispatch({ type: 'fail', failure: explain(new WritesRefused('erase-userdata: userdata', undefined, true), 2, 'maybe') });
      return;
    case 'error-undo-other-request':
      dispatch({ type: 'start', flow: 'undo', now: Date.now() - 8000 });
      dispatch({ type: 'fail', failure: explain(new PendingReset('ask-first', 'bootonce-bootloader', 'misc: bootonce-bootloader'), 3, 'none', false, undefined, 2) });
      return;
    case 'error-pending-reset': {
      install();
      let err: unknown;
      try { assertNoPendingReset(wipeMessage(), 'misc'); } catch (e) { err = e; }
      dispatch({ type: 'fail', failure: explain(err, 2, 'none') });
      return;
    }
    case 'error-pending-recovery': {
      dispatch({ type: 'undo', patch: { depth: 'keep', appsBack: true, tried: true } });
      dispatch({ type: 'start', flow: 'undo', now: Date.now() - 8000 });
      const other = new Uint8Array(BCB_BYTES);
      other.set(new TextEncoder().encode('bootonce-bootloader'));
      let err: unknown;
      try { assertNoPendingReset(other, 'misc'); } catch (e) { err = e; }
      dispatch({ type: 'fail', failure: explain(err, 3, 'none', false, 'apps', 2) });
      return;
    }
    case 'error-undo-denied':
      dispatch({ type: 'start', flow: 'undo', now: Date.now() });
      dispatch({ type: 'fail', failure: explain(new Error('access denied'), 2, 'none', false, undefined, 2) });
      return;
    case 'error-written':
      install();
      dispatch({ type: 'log', line: '10:15:00 vbmeta flashed and verified' });
      dispatch({ type: 'fail', failure: {
        ...explain(new Error('boot: read-back does not match what was written'), 2, 'verified'),
        backup: { name: `${plan.idPrefix}-20261112-101500.zip`, info: demoBackupInfo(sim.backupInfo), hint: t('backup.demoHint') },
      } });
      return;
    case 'error-wrong-chip': // the connect step's first read, as kiln-core's rockusb.ts words it: a chip none of the brand's other panels has
    case 'error-wrong-chip-known': // the same on a Wall Display X1i or X2i, with the chip only the XL has
      install();
      dispatch({ type: 'fail', failure: explain(new Error(`the chip says ${which === 'error-wrong-chip' ? 'PX30' : '3566'}, not 3326. This isn't the device Kiln expects; nothing was changed.`), 1, 'none') });
      return;
    default: {
      // every other way explain.ts can put a failure, one demo each (ERRORS)
      const e = ERRORS[which as keyof typeof ERRORS];
      if (!e) return;
      // an earlier try that got as far as writing the system left its backup
      if (e.earlier === 'written') dispatch({ type: 'backup', backup: { id: `${plan.idPrefix}-20261112-101500`, created: '', bootWasPatched: false, files: plan.parts.map((part) => ({ part, size: 1 << 20, sha256: '' })) } });
      install();
      dispatch({ type: 'fail', failure: explain(e.error, e.at, e.written ?? 'none', e.installed, e.earlier, 1, e.stop) });
      // after the session's own note of this stop, which can't know what a demo pretends
      const again = which === 'error-maskrom-again' ? { reason: 'maskromSilent', step: 'read' } as const
        : which === 'error-stopped-again' ? { reason: 'usbSilent', step: 'read' } as const
        : which === 'error-not-started-again' ? { reason: 'startup' } as const : undefined;
      const { failure } = session.store.state;
      if (again && failure) {
        for (const _ of [1, 2]) noteStop(session.standard.id);
        tieStop(failure, { ...again, try: 2 });
      }
    }
  }
}

const SWITCH_ON = {
  'switch-on': 'nothing', 'switch-on-silent': 'nothing', 'switch-on-unreadable': 'unreadable', 'switch-on-hears': 'talking', 'switch-on-started': 'started', 'switch-on-passed': 'passed',
} as const satisfies Partial<Record<Demo, Heard>>;

const noAnswer = (maskromHint = false) => ({
  error: new LoaderStopped('silent', new Error('USB read timed out after 10 s').message, { maskromHint }),
  at: 2,
});

/** A made-up table for `error-layout`. */
const DEMO_TABLE = ([['uboot', 0x4000, 0x2000], ['misc', 0x8000, 0x2000], ['boot', 0x22000, 0x10000], ['cache', 0x8c000, 0xc0000]] as const)
  .map(([name, startLba, sectors]) => ({ name, startLba, endLba: startLba + sectors - 1, sectors, bytes: sectors * 512 }));

/** The failures explain.ts tells apart, as the engine raises them: each its own ?demo=error-…, for the error screen. */
const ERRORS: Partial<Record<Demo, { error: unknown; at: number; written?: Written; installed?: boolean; earlier?: Changed; stop?: InstallStop }>> = {
  'error-no-recovery': { error: new DOMException('No device selected.', 'NotFoundError'), at: 1 },
  'error-in-android': { error: new LoaderStopped('android', 'USB ID 2207:0006'), at: 1 },
  'error-maskrom': noAnswer(true),
  'error-maskrom-again': noAnswer(true),
  'error-no-answer': noAnswer(),
  'error-stopped-again': noAnswer(),
  'error-serial-nothing': { error: new SerialStopped('nothing'), at: 2 },
  'error-serial-unreadable': { error: new SerialStopped('unreadable'), at: 2 },
  'error-serial-started': { error: new SerialStopped('started'), at: 2 },
  'error-serial-passed': { error: new SerialStopped('passed'), at: 2 },
  'error-serial-held': { error: new SerialStopped('held'), at: 1 },
  'error-serial-gone': { error: new SerialStopped('gone'), at: 2 },
  'error-denied': { error: new Error('access denied'), at: 1 },
  'error-denied-written': { error: new Error('access denied'), at: 1, earlier: 'written' },
  'error-secure-boot': { error: new Error('secure boot is enabled on this chip (SID+0xa0 = 0x00000001): its boot ROM only runs signed code'), at: 1 },
  'error-not-this-panel': { error: new Error('this does not look like the expected device (product sunxi, boot 0, super 0). Nothing was changed.'), at: 2 },
  'error-layout': { error: new LayoutMismatch('cache is at LBA 0x8c000, 786432 sectors, not 0x8c000, 131072. This isn\'t the layout Kiln expects', 'PX30', DEMO_TABLE), at: 2 },
  'error-usb-unreliable': { error: new Error('the two reads of boot differ'), at: 2, stop: { check: 'bootMismatch' } },
  'error-download': { error: new AssetError('could not download magisk: HTTP 503', 'assetDownload', 'magisk', 503), at: 2 },
  'error-splash-logo': { error: new BootImageRefused(t('diagnosis.check.missingKernelLogo'), { kind: 'missingKernelLogo' }), at: 2, stop: { check: 'bootPrepare' } },
  'error-backup-verify': { error: new BackupIntegrityError(t('diagnosis.check.backupVerify')), at: 2, stop: { check: 'backupVerify' } },
  'error-loader-unconfirmed': { error: new Error(t('diagnosis.unconfirmed')), at: 2, written: 'maybe', stop: { check: 'bootInspect', loader: 'unconfirmed' } },
  // the app from its newest release (wizard/assets.ts), after the new software is in place
  'error-release': { error: new Error('Couldn\'t download Glassworks 1.0.0 (the download proxy sent nothing for 30 s)'), at: 3, installed: true },
  'error-no-release': { error: new Error('There\'s no Glassworks release to install yet'), at: 3, installed: true },
  'error-not-started': { error: new StartupUnconfirmed(), at: 3, installed: true },
  'error-not-started-again': { error: new StartupUnconfirmed(), at: 3, installed: true },
  'error-adb-held': { error: new Error('another program holds the panel\'s adb connection: run "adb kill-server" on this computer and try again'), at: 3, installed: true },
  'error-backup-refused': { error: new BackupRefused('this backup has no super partition'), at: 1, earlier: 'written' },
  'error-loader-copy': { error: new BackupRefused(LOADER_STORAGE_ERROR), at: 2 },
  'error-nothing-picked': { error: new DOMException('No device selected.', 'NotFoundError'), at: 3, installed: true },
  'error-earlier': { error: new Error('transfer error: the device was disconnected'), at: 2, earlier: 'unknown' },
  'error-unknown': { error: new Error('something Kiln has no words for'), at: 2 },
  'error-unknown-written': { error: new Error('something Kiln has no words for'), at: 2, written: 'maybe' },
};

/**
 * ?demo=selftest: what #27 asks of the bundler, checked in the built page. bootpatch.wasm loads from
 * where Next put it, and every staged blob downloads and passes its SHA-256 (the APK through
 * Refract). Results go to the technical log; the page title ends in PASS or FAIL.
 */
async function selfTest(session: Session) {
  const { dispatch } = session.store;
  const say = (line: string) => dispatch({ type: 'log', line: `selftest ${line}` });
  dispatch({ type: 'start', flow: 'install', now: Date.now() });
  let ok = true;
  try {
    const c = await loadCompressor();
    const text = new TextEncoder().encode('kiln '.repeat(1000));
    const back = c.gunzip(c.gzip(text));
    if (back.length !== text.length || !back.every((x, i) => x === text[i])) throw new Error('gzip round trip differs');
    say('bootpatch.wasm loaded; gzip round trip OK');
    say(`isMagiskPatched(demo boot) = ${await isMagiskPatched(demoBootImage())}`);
  } catch (e) { ok = false; say(`FAIL wasm: ${(e as Error).message}`); }
  const assets = new Assets<string>(withBase('/assets/'));
  let list: Awaited<ReturnType<typeof assets.getManifest>>['assets'] = [];
  try {
    list = (await assets.getManifest()).assets;
  } catch (e) { ok = false; say(`FAIL manifest: ${(e as Error).message}`); }
  for (const [i, a] of list.entries()) {
    try {
      const b = await assets.get(a.name);
      say(`${a.name} ${fmtSize(b.length)} sha256 OK (${/^https?:/.test(a.path) ? 'Refract' : 'static'})`);
    } catch (e) { ok = false; say(`FAIL ${a.name}: ${(e as Error).message}`); }
    dispatch({ type: 'progress', p: { overall: (i + 1) / list.length * 0.97, phase: 'backup', phasePct: 0, title: `Checked ${i + 1} of ${list.length} files`, sub: '' } });
  }
  say(ok ? 'PASS' : 'FAIL');
  document.title = `selftest ${ok ? 'PASS' : 'FAIL'}`;
}
