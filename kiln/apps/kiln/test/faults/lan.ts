import { vi } from 'vitest';
import { BACK_FROM_SIGN_IN, cameBackFromSignIn, DONE, LanSession, PAIR, SIGN_IN_HERE, type LanDeps } from '../../src/lan/lanSession';
import { check } from './recorder';
import { CODE, fakePanel } from './lanPanel';

export const address = 'http://192.0.2.20:8123';
export type Fault = 'close tab' | 'restart' | 'change Wi-Fi' | 'lose reply';
export type Cut = { at: number; fault: Fault };

// One browser and one panel. The panel applies a request before the reply
// crosses this boundary. Closing abandons the page, including all its timers.
export class LanRun {
  readonly panel = fakePanel({ online: false });
  readonly trace: string[] = [];
  readonly savedAt: number[] = [];
  readonly saves: string[] = [];
  private page!: LanSession;
  private path?: string;
  private offline = false;
  private stage = '';
  hit = false;

  constructor(private readonly cut?: Cut) {
    this.panel.st.panes = [{ id: 'assist', title: 'Voice', detail: '', on: false }];
    this.panel.deliver = (op, ok) => {
      if (ok && op !== 'state' && op !== 'wifi.scan') {
        this.saves.push(op);
        if (op === 'wifi.join') this.panel.st.online = true;
      }
      // A write succeeded. Only the real SetupChannel timeout can detect a missing answer.
      return !this.step(op);
    };
  }

  private step(name: string) {
    this.trace.push(`${this.stage} / ${name}`);
    this.savedAt.push(this.saves.length);
    if (this.trace.length !== this.cut?.at) return false;
    this.hit = true;
    if (this.cut.fault === 'restart' || this.cut.fault === 'change Wi-Fi') {
      // LanSetup sessions live in RAM and are bound to the browser's address.
      this.offline = true;
      this.panel.paired = false;
      if (this.cut.fault === 'restart') this.panel.shown = false;
      else {
        this.panel.st.ip = '192.0.2.11';
        this.panel.st.ha.signinUrl = 'http://192.0.2.11:8099/signin';
      }
    }
    return true;
  }

  private async response<T>(name: string, value: T): Promise<T> {
    if (!this.step(name)) return value;
    if (this.cut?.fault === 'close tab') {
      // The browser never received the pairing response's Set-Cookie.
      if (name === `POST ${PAIR}`) this.panel.paired = false;
      return new Promise<never>(() => {});
    }
    throw new TypeError('Failed to fetch');
  }

  private readonly fetch: LanDeps['fetch'] = async (path, init) => {
    if (this.offline) throw new TypeError('Failed to fetch');
    const ending = path === DONE && this.panel.paired;
    const reply = await this.panel.fetch(path, init);
    if (ending) this.saves.push('done');
    return this.response(`${init?.method ?? 'GET'} ${path}`, reply);
  };

  private readonly openStream: LanDeps['openStream'] = async () => {
    if (this.offline) throw new Error('unreachable');
    const io = await this.panel.openStream();
    return this.response('open channel', {
      ...io,
      write: async bytes => {
        if (this.offline) throw new Error('connection lost');
        await io.write(bytes);
      },
    });
  };

  private load(hash = '') {
    vi.clearAllTimers();
    this.path = undefined;
    this.page = new LanSession({
      fetch: this.fetch, openStream: this.openStream, sleep: this.panel.sleep,
      navigate: path => { this.path = path; this.step('navigate'); },
      backFromSignIn: cameBackFromSignIn({ hash, pathname: '/setup', search: '' }, { replaceState() {} }),
    });
    return this.page.start();
  }

  private get view() { return this.page.state.view; }

  private async act(name: string, action: () => void | Promise<void>) {
    this.stage = name;
    let settled = false;
    const work = this.page ? this.page.click(name, action) : Promise.resolve(action());
    void work.then(() => { settled = true; });
    await vi.advanceTimersByTimeAsync(0); // also drain peek() and signIn(), which run outside click()
    if (this.hit && this.cut?.fault === 'close tab') return false;
    if (this.hit && (!settled || (name === 'sign in' && !this.path))) {
      await vi.advanceTimersByTimeAsync(36_000); // longest setup timeout is panes.set (35 s)
    }
    check(settled, `${name} never settled`);
    await work;
    const v = this.page?.state.view;
    // Only the panel knows whether it answered this step: the page asks, and the person presses again.
    if (this.hit && this.cut?.fault === 'lose reply' && ['dashboard', 'panes', 'radio'].includes(name) &&
      v?.at === 'setup' && 'error' in v.setup && v.setup.error?.includes('The connection dropped')) await this.page.click(name, action);
    if (!this.hit) this.step('screen');
    return !this.hit || this.cut?.fault === 'lose reply';
  }

  private setup(phase: string) {
    const v = this.view;
    check(v.at === 'setup' && v.setup.phase === phase, `expected ${phase}, got ${JSON.stringify(v)}`);
  }

  async run() {
    const p = this.panel;
    if (!await this.act('hotspot', () => this.load())) return;
    check(this.page.state.view.at === 'pair', 'pairing skipped');
    if (!await this.act('show code', () => this.page.showCode())) return;
    if (!await this.act('pair', () => this.page.enterCode(CODE))) return;
    this.setup('wifi');
    if (!await this.act('join', () => this.page.joinWifi('Example-Home', ''))) return;
    check(p.joined?.ssid === 'Example-Home', 'network missing');
    const joined = this.view;
    check(joined.at === 'setup' && joined.setup.phase === 'wifi' && joined.setup.joining?.step === 'join' &&
      joined.setup.joinNote, 'missing network handoff instructions');
    // Joining closes the hotspot. Open the panel on its new address and pair there.
    p.paired = false;
    if (!await this.act('LAN', () => this.load())) return;
    if (!await this.act('LAN code', () => this.page.showCode())) return;
    if (!await this.act('LAN pair', () => this.page.enterCode(CODE))) return;
    this.setup('ha');
    this.page.haAddress = address;
    if (!await this.act('sign in', () => this.page.signIn(address))) return;
    check(this.path === SIGN_IN_HERE && p.st.ha.url === address, 'wrong sign-in destination');
    vi.clearAllTimers(); // the page is now the panel's sign-in, in the same tab
    if (this.step('before callback')) return;
    Object.assign(p.st.ha, { signedIn: true, dashboards: ['Default', 'Room'], dashboard: 'Default' });
    this.saves.push('sign-in');
    if (this.step('callback saved')) return;
    if (!await this.act('return', () => this.load(BACK_FROM_SIGN_IN))) return;
    this.setup('ha');
    if (!await this.act('dashboard', () => this.page.saveHa(address, 'Room'))) return;
    this.setup('panes');
    if (!await this.act('panes', () => this.page.applyPanes({ assist: true }))) return;
    this.setup('radio');
    if (!await this.act('radio', () => this.page.applyRadio('zigbee_tcp'))) return;
    this.setup('radio-next');
    if (!await this.act('finish', () => this.page.finish())) return;
    this.confirmDone();
  }

  private confirmDone() {
    const v = this.page.state.view;
    check(v.at === 'done' && !this.panel.paired, 'expected Done with pairing ended');
    check(this.panel.st.ha.signedIn && this.panel.st.ha.url === address, 'lost sign-in');
    check(this.panel.st.ha.dashboard === 'Room' && this.panel.st.panes?.[0]?.on, 'lost selections');
    check(this.panel.st.radio.mode === 'zigbee_tcp', 'lost radio mode');
  }

  async reopen() {
    const p = this.panel;
    const saved = [...this.saves];
    const paired = p.paired;
    this.offline = false;
    this.stage = 'reopen';
    await this.load();
    if (!paired) {
      const v = this.view;
      check(v.at === 'pair' && v.open, 'missing invitation to pair again');
      if (!saved.includes('done')) {
        await this.page.showCode();
        await this.page.enterCode(CODE);
      }
    }
    check(this.saves.length === saved.length, 'reopening changed panel settings');
    check(p.st.ha.signedIn === saved.includes('sign-in'), 'sign-in changed');
    check(p.st.ha.url === (saved.includes('set_ha') ? address : ''), 'address changed');
    check(!!p.st.panes?.[0]?.on === saved.includes('panes.change'), 'pane selection changed');
    check(p.st.radio.mode === (saved.includes('set_radio') ? 'zigbee_tcp' : 'off'), 'radio mode changed');
    if (saved.includes('ha.set_dashboard')) check(p.st.ha.dashboard === 'Room', 'dashboard changed');
    if (saved.includes('done')) return;
    if (!saved.includes('wifi.join')) return this.setup('wifi');
    const v = this.view;
    check(v.at === 'setup', 'did not resume setup');
    const s = v.setup;
    if (s.phase === 'ha') {
      check(s.ha.url === p.st.ha.url && s.ha.signedIn === p.st.ha.signedIn, 'page lost address or sign-in');
      if (saved.includes('ha.set_dashboard')) check(s.ha.dashboard === 'Room', 'lost dashboard');
    }
    const expected = saved.includes('set_radio') ? 'radio-next' : saved.includes('panes.change') ? 'radio'
      : saved.includes('ha.set_dashboard') ? 'panes' : 'ha';
    check(s.phase === expected || (s.phase === 'ha' && s.note?.includes('kept what you\'ve set so far')), `expected ${expected} or the kept-settings note after reconnect`);
  }
}
