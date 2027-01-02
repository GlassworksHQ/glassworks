// The standard flow after an install (App, Wi-Fi, Home Assistant, Shards, Panes, Radio, Done) on one panel that keeps
// its settings across connections. Each command, stream and reply is a numbered step; a cut hits one of them.
import type { PanelShell } from '@glassworks/adb';
import { IMPROV_SOCKET } from '@glassworks/app-adb';
import { PacketReader, PacketType, Rpc, State, frame as packet, parseResult, strings, type ByteStream } from '@glassworks/improv-serial';
import { SETUP_SOCKET, type SetupState } from '@glassworks/setup-channel';
import { vi } from 'vitest';
import type { StandardFrame } from '../../src/standard/frame';
import { StandardSession } from '../../src/standard/session';
import { registry } from '../../src/wizard/registry';
import { check } from './recorder';
import { noPanel } from '../closed-list';

/**
 * `cable`: this step and everything after it on this connection fails. `lost`: it happens, and nothing answers.
 * `late`: it answers after 40 s. `reload`: it happens, and the tab starts over. `swap`: as `cable`, and another frame's
 * device is plugged in instead. `twin`: as `swap`, with another panel of the same model. Both take a while to connect.
 * `nameless`: as `twin`, and neither panel reports a serial. `reload-twin`: as `reload`, with another panel on the cable.
 */
export type SetupFault = 'cable' | 'lost' | 'late' | 'reload' | 'swap' | 'twin' | 'nameless' | 'reload-twin';
export const SETUP_FAULTS: readonly SetupFault[] = ['cable', 'lost', 'late', 'reload', 'swap', 'twin', 'nameless', 'reload-twin'];
const PULLED: readonly SetupFault[] = ['cable', 'swap', 'twin', 'nameless'];
/** Another panel of this model is on the cable. */
const TWIN: readonly (SetupFault | undefined)[] = ['twin', 'nameless', 'reload-twin'];
const RELOAD: readonly (SetupFault | undefined)[] = ['reload', 'reload-twin'];
/** How long a device that was just plugged in takes to answer. */
const SLOW_MS = 6000;
export interface SetupCut { at: number; fault: SetupFault }

const HOME = 'Home Net', OLD = 'Old Net', IP = '192.0.2.50', URL = 'http://192.0.2.20:8123';

/** What the panel keeps. */
class Device {
  ssid?: string;
  readonly st: SetupState;
  constructor(readonly frame: StandardFrame, joined: boolean) {
    this.ssid = joined ? OLD : undefined;
    this.st = {
      ip: joined ? IP : undefined, online: joined,
      ha: { discovered: 'http://homeassistant.local:8123', url: '', signedIn: false, signinUrl: `http://${IP}:8099/signin`, dashboards: ['Default', 'Tablet'], dashboard: 'Default', engine: 'browser' },
      shards: [{ id: 'photos', name: 'Photos', description: '', uses: [] }],
      panes: ['assist', 'radio'].map((id) => ({ id, title: id, detail: '', on: id === 'radio' })),
      radio: { mode: 'off', status: 'Off', helper: true, answered: false, options: ['off', 'zigbee_tcp'].map((id) => ({ id, label: id, detail: '' })) },
    };
    if (!frame.steps.includes('radio')) delete (this.st as Partial<SetupState>).radio;
  }
  join(ssid: string) { this.ssid = ssid; this.st.ip = IP; this.st.online = true; }
}

export class SetupRun {
  readonly trace: string[] = [];
  readonly screens: string[] = [];
  readonly device: Device;
  private hit = false;
  private plugged = true;
  private session: StandardSession;
  /** Another device is on the cable: another frame's, or another panel of this model. */
  private swapped?: SetupFault;
  readonly strangerAsked: string[] = [];
  strangersOpen = 0;
  /** The steps before the first one that set up this panel, and those until Done: a tab that starts over in between has to ask. */
  readonly underWay = { from: Infinity, to: Infinity };

  constructor(readonly frame: StandardFrame, private readonly o: { joined: boolean; cut?: SetupCut }) {
    this.device = new Device(frame, o.joined);
    this.session = this.open();
  }

  /** The page, freshly loaded. */
  private open(): StandardSession {
    const session = new StandardSession({
      standard: this.frame,
      devices: {
        knownAdb: async () => {
          if (this.replugged) await new Promise((r) => { setTimeout(r, SLOW_MS); });
          return this.plugged ? this.connection() : undefined;
        },
        requestAdb: async () => { if (!this.plugged) throw noPanel(); return this.connection(); },
      },
      loadKey: async () => ({ publicKey: 'QAAA kiln@test' }) as never,
      openTab: () => ({ location: { href: '' }, closed: false, close() {} }) as unknown as Window,
    });
    // the browser's list opens by itself: the person clicks it as soon as it shows
    session.asks.open = (_, action) => action();
    session.store.subscribe(() => {
      const { screen, setup } = session.store.state;
      if (screen === 'setup' && setup.phase !== 'waiting') this.underWay.from = Math.min(this.underWay.from, this.trace.length);
      if (screen === 'done') this.underWay.to = Math.min(this.underWay.to, this.trace.length);
    });
    registry.set({ session, frame: this.frame, base: '/set-up' } as unknown as Parameters<typeof registry.set>[0]);
    return session;
  }

  /** One USB connection. Unplugged, it never works again; plugging in gives a new one. */
  private replugged = false;

  private connection(): PanelShell {
    if (this.swapped) return this.stranger(this.swapped);
    const link = { gone: false };
    const lost = () => new DOMException('The device was disconnected.', 'NetworkError');
    /** Numbers one step and applies its cut. `undefined`: it goes on. */
    const step = (name: string): SetupFault | undefined => {
      if (link.gone) throw lost();
      this.trace.push(name);
      if (this.trace.length !== this.o.cut?.at) return undefined;
      this.hit = true;
      if (PULLED.includes(this.o.cut.fault)) {
        link.gone = true;
        this.plugged = false;
        this.replugged = true;
        this.swapped = this.o.cut.fault === 'cable' ? undefined : this.o.cut.fault;
        throw lost();
      }
      if (RELOAD.includes(this.o.cut.fault)) this.reload = true;
      return this.o.cut.fault;
    };
    const stream = (name: string, serve: (data: Uint8Array, send: (d: Uint8Array, ms?: number) => void) => string): ByteStream => {
      let cb: (d: Uint8Array) => void = () => {};
      return {
        onData: (f) => { cb = f; },
        close: async () => {},
        write: async (data) => {
          if (link.gone) throw lost();
          const replies: [Uint8Array, number][] = [];
          const op = serve(data, (d, ms = 0) => { replies.push([d, ms]); });
          const fault = step(`${name} ${op}`);
          if (fault === 'lost' || RELOAD.includes(fault)) return;
          for (const [d, ms] of replies) setTimeout(() => { if (!link.gone) cb(d); }, ms + (fault === 'late' ? 40_000 : 0));
        },
      };
    };
    const answer = async <T>(name: string, value: () => T, signal?: AbortSignal): Promise<T> => {
      const fault = step(name);
      const done = value();
      if (!fault) return done;
      return new Promise((resolve, reject) => {
        signal?.addEventListener('abort', () => { reject(signal.reason as Error); });
        if (fault === 'late') setTimeout(() => { resolve(done); }, 40_000);
      });
    };
    return {
      ...{ serial: this.o.cut?.fault === 'nameless' ? '18d1x4ee7' : 'first-panel' },
      run: (cmd, signal) => answer(`adb ${cmd.split(' ').slice(0, 3).join(' ')}`, () => ({ out: this.shell(cmd), code: 0 }), signal),
      push: async () => { await answer('adb push', () => undefined); },
      openStream: (service) => answer(`open ${service.replace('localabstract:', '')}`, () => (service === IMPROV_SOCKET ? stream('Improv', (d, send) => this.improv(d, send))
        : service === SETUP_SOCKET ? stream('setup', (d, send) => this.channel(d, send)) : stream(service, () => 'write'))),
    };
  }

  /** Another panel: it only ever gets asked what it is. */
  private stranger(kind: SetupFault): PanelShell {
    this.strangersOpen++;
    const id = TWIN.includes(kind) ? this.frame.id : this.frame.id === 'aqara-s1-plus' ? 'lululemon-mirror' : 'aqara-s1-plus';
    return {
      ...{ serial: kind === 'nameless' ? '18d1x4ee7' : 'other-panel', close: async () => { this.strangersOpen--; } },
      run: async (cmd) => { this.strangerAsked.push(cmd); return { out: cmd === 'getprop ro.glassworks.frame.id' ? id : '', code: 0 }; },
      push: async () => { this.strangerAsked.push('push'); },
      openStream: async (service) => { this.strangerAsked.push(service); throw new Error('not here'); },
    };
  }
  private reload = false;

  private shell(cmd: string): string {
    const pkg = this.frame.appId.package;
    if (cmd.startsWith('grep -c')) return '1\n';
    if (cmd === 'settings get global wifi_on') return '1\n';
    if (cmd === `pm path ${pkg}`) return `package:/data/app/${pkg}-1/base.apk\n`;
    if (cmd === 'dumpsys wifi' && this.device.ssid) return `mWifiInfo SSID: ${this.device.ssid}, BSSID: 02:00:00:00:00:01, Supplicant state: COMPLETED, RSSI: -48, Net ID: 0, score: 60\n`;
    return '';
  }

  private channel(data: Uint8Array, send: (d: Uint8Array, ms?: number) => void): string {
    const m = JSON.parse(new TextDecoder().decode(data)) as { id: number; op: string; url?: string; dashboard?: string; engine?: 'vitro' | 'browser'; ids?: string[]; on?: string; off?: string; mode?: string };
    const { st } = this.device;
    if (m.op === 'set_ha') { st.ha.url = new globalThis.URL(m.url ?? '').origin; st.ha.dashboard = 'Default'; }
    if (m.op === 'ha.set_dashboard') { st.ha.dashboard = m.dashboard; st.ha.engine = m.engine ?? st.ha.engine; }
    if (m.op === 'shards.install') st.shards = st.shards?.filter((s) => !m.ids?.includes(s.id));
    if (m.op === 'panes.change') for (const p of st.panes ?? []) { if (m.on?.split(',').includes(p.id)) p.on = true; else if (m.off?.split(',').includes(p.id)) p.on = false; }
    if (m.op === 'radio.answer') st.radio.answered = true;
    if (m.op === 'set_radio') { st.radio.mode = m.mode!; st.radio.answered = true; st.radio.status = `ok ${m.mode}`; }
    send(new TextEncoder().encode(`${JSON.stringify({ id: m.id, ok: true, state: st })}\n`), 50);
    return m.op;
  }

  private improv(data: Uint8Array, send: (d: Uint8Array, ms?: number) => void): string {
    const result = (cmd: number, ss: string[], ms = 0) => { const b = strings(...ss); send(packet(PacketType.RpcResult, Uint8Array.of(cmd, b.length, ...b)), ms); };
    for (const p of new PacketReader().push(data)) {
      const cmd = p.data[0] ?? -1;
      if (cmd === Rpc.RequestState) { send(packet(PacketType.State, Uint8Array.of(this.device.ssid ? State.Provisioned : State.Ready))); return 'state'; }
      if (cmd === Rpc.ScanWifi) { result(cmd, [HOME, '-48', 'YES'], 50); result(cmd, [], 100); return 'scan'; }
      if (cmd === Rpc.WifiSettings) {
        const [ssid = ''] = parseResult(p.data).strings;
        // the cut decides whether the panel ever got it
        if (!this.beforeApply()) this.device.join(ssid);
        send(packet(PacketType.State, Uint8Array.of(State.Provisioning)), 50);
        result(cmd, [`http://${IP}:6053`], 3000);
        return 'join';
      }
    }
    return 'other';
  }

  /** The next step is the one the cable is pulled at: the panel never got it. */
  private beforeApply(): boolean { return !!this.o.cut && PULLED.includes(this.o.cut.fault) && this.trace.length + 1 === this.o.cut.at; }

  // ---- the person --------------------------------------------------------------------------------

  /** What the screen shows, or undefined while Kiln works. */
  private action(): [string, () => Promise<void> | void] | undefined {
    const s = this.session, w = s.store.state;
    if (w.screen === 'error') return [`error: ${w.failure?.title}`, () => s.click('resume', () => s.route('resume'))];
    if (w.screen !== 'setup' || w.busy) return undefined;
    const p = w.setup;
    const go = (name: string, run: () => Promise<void> | void): [string, () => Promise<void> | void] => [name, () => s.click(name, run)];
    switch (p.phase) {
      case 'settings': return p.installing && !p.error ? undefined : go(p.error ? `App: ${p.error}` : 'App', () => s.installApp({ clock24: true, keyboard: false }));
      case 'wifi':
        if (p.joining) {
          if (p.joining.step === 'ok') return go('joined', () => s.homeAssistant());
          return p.joining.step === 'err' ? go(`Wi-Fi: ${p.joining.error}`, () => s.wifi()) : undefined;
        }
        if (p.unreachable) return go('Wi-Fi unreachable', () => s.wifi());
        if (p.on && !p.changing) return p.on.ssid === HOME ? go('on Wi-Fi', () => s.homeAssistant()) : go('change Wi-Fi', () => s.scanWifi());
        return p.networks ? go('pick', () => s.joinWifi(HOME, 'made-up')) : undefined;
      case 'ha':
        if (p.busy || p.signingIn) return undefined;
        if (!p.ha.signedIn) return [p.error ? `sign in: ${p.error}` : 'sign in', () => { s.signIn(URL); }];
        return go(p.error ? `dashboard: ${p.error}` : 'dashboard', () => s.saveHa(p.ha.url ?? URL, 'Tablet', 'vitro'));
      case 'shards': return p.busy ? undefined : go(p.error ? `shards: ${p.error}` : 'shards', () => s.installShards(['photos']));
      case 'panes': return p.busy ? undefined : go(p.error ? `panes: ${p.error}` : 'panes', () => s.applyPanes({ assist: true, radio: true }));
      case 'radio': return p.busy ? undefined : go(p.error ? `radio: ${p.error}` : 'radio', () => s.applyRadio('zigbee_tcp'));
      case 'radio-next': return go('radio steps', () => { s.finish(); });
      default: return undefined;
    }
  }

  async complete(): Promise<this> {
    let s = this.session;
    try {
      void s.route('resume');
      for (let presses = 0; presses < 40; presses++) {
        let next: ReturnType<SetupRun['action']>;
        // seven minutes of virtual time: longer than every deadline of set-up
        for (let t = 0; t < 420 && !(next = this.action()) && s.store.state.screen !== 'done'; t++) {
          await vi.advanceTimersByTimeAsync(1000);
          if (this.reload) {
            this.reload = false;
            if (this.o.cut?.fault === 'reload-twin') this.swapped = 'reload-twin';
            s.close();
            s = this.session = this.open();
            this.screens.push('reload');
            void s.route('resume');
            continue;
          }
          const { wrongFrame, samePanel } = s.store.state;
          if (wrongFrame || samePanel) {
            // Kiln says that it is another device and stops. Back to the right one.
            const { swapped } = this;
            if (samePanel === 'unsure' && !swapped) { // the first panel again, and Kiln can't know
              check(this.o.cut?.fault === 'nameless' || RELOAD.includes(this.o.cut?.fault), `asked about ${this.o.cut?.fault}`);
              this.screens.push('same device');
              s.answerSamePanel('same');
              continue;
            }
            check(wrongFrame ? swapped === 'swap' : TWIN.includes(swapped) && samePanel === (swapped === 'twin' ? 'other' : 'unsure'), `asked ${samePanel} for ${swapped}`);
            check(this.strangerAsked.every((c) => /^(getprop|pm list packages)/.test(c)), `asked another device: ${this.strangerAsked.join(', ')}`);
            this.swapped = undefined;
            this.screens.push('another device');
            if (wrongFrame) s.dismissWrongFrame();
            else s.answerSamePanel('again');
          }
          const p = s.store.state.setup;
          if (p.phase === 'ha' && p.signingIn && this.device.st.ha.url) this.device.st.ha.signedIn = true; // signed in on the panel's page
        }
        if (s.store.state.screen === 'done') {
          this.finished();
          return this;
        }
        const p = s.store.state.setup;
        check(next, `no way on: ${s.store.state.screen} ${p.phase} ${JSON.stringify(p).slice(0, 180)} after ${this.screens.slice(-3).join(' > ')}`);
        this.screens.push(next[0]);
        check(!/undefined|Cannot read|TypeError|is not a function|\[object|the panel did not answer|couldn't send/.test(next[0]), `not for people: ${next[0]}`);
        this.plugged = true; // back in, once the screen asks for something
        const pressed = Promise.resolve(next[1]());
        pressed.catch(() => {});
        await Promise.race([pressed, vi.advanceTimersByTimeAsync(0)]);
        await vi.advanceTimersByTimeAsync(0);
      }
      throw new Error(`never finished: ${this.screens.slice(-6).join(' > ')}`);
    } finally { registry.clear(); s.close(); await vi.advanceTimersByTimeAsync(0); }
  }

  /** Done has to be true. */
  private finished() {
    check(!JSON.stringify(this.session.store.state).includes('-panel"'), 'a serial is in the state');
    const { device: { ssid, st }, frame: { steps } } = this;
    const said = this.screens.join(' > ');
    if (this.o.cut) check(this.hit, 'replay missed cut');
    check(this.strangersOpen === 0, `another device is still open`);
    if (this.o.cut?.fault === 'swap' || TWIN.includes(this.o.cut?.fault)) check(this.strangerAsked.every((c) => /^(getprop|pm list packages)/.test(c)), `wrote to another device: ${this.strangerAsked.join(', ')}`);
    if (steps.includes('wifi')) check(ssid === HOME, `Done on ${ssid ?? 'no Wi-Fi'}: ${said}`);
    if (steps.includes('home-assistant')) {
      check(st.ha.url === URL && st.ha.signedIn, `Done without a sign-in: ${said}`);
      check(st.ha.dashboard === 'Tablet' && st.ha.engine === 'vitro', `Done without the dashboard: ${said}`);
    }
    if (steps.includes('shards')) check(!st.shards?.length, `Done without the shard: ${said}`);
    if (steps.includes('panes')) check(st.panes?.every((p) => p.on), `Done without the panes: ${said}`);
    if (steps.includes('radio')) check(st.radio.mode === 'zigbee_tcp', `Done without the radio: ${said}`);
  }
}

