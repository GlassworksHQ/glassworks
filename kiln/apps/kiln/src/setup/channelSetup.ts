// The setup steps that run over the app's setup channel: Home Assistant (the address, sign-in on the
// panel's own page) and the radio role. The same code whether the channel comes over USB (Kiln's wizard,
// through adb) or the LAN (the panel's own page, #34): only `open` differs.
import { DEFAULT_PANEL } from '@glassworks/frames/words';
import { candidates, DEFAULT_DASHBOARD, type DashboardEngine, kilnSignInUrl, NoAnswer, NOT_PAIRED, NotSent, openSignInWindow, Refused, serverPart, validHaUrl, type SetupChannel, type SetupState, type WifiNetwork, type PaneChanges } from '@glassworks/setup-channel';
import type { Setup, SetupOffers } from '../wizard/state';
import { setupText as t } from '../i18n/setup';
import { panelSaid } from '../lan/panelSaid';
import { radioPlan, type PanelApp } from './radioPlan';

export interface ChannelSetupDeps {
  /** How a sentence names the device. */
  the?: string;
  /** Opens the app's setup channel, trying `tries` times while `wanted`; undefined when the panel has none (an older app). */
  open(tries: number, wanted: () => boolean): Promise<SetupChannel | undefined>;
  /** A line for the technical log: what the screen says in other words. */
  note?(line: string): void;
  /** The step on screen now. */
  phase(): Setup;
  show(setup: Setup): void;
  /** Which choices the app offers: said each time its setup state comes, so the rail can list it. */
  offered?(steps: SetupOffers): void;
  /** Whether the frame has this step (its data, standard/frame.ts): one it leaves out is passed over. Only the USB wizard opts into Shards. */
  has?(step: 'home-assistant' | 'shards' | 'panes' | 'radio'): boolean;
  /** Still on the setup screen: an answer that comes after the person moved on changes nothing. */
  here(): boolean;
  /** Setup is over (Finish, Skip, or an older app that has no channel). A promise keeps the button busy until it settles. */
  done(): void | Promise<void>;
  /** The app stopped answering at the radio step: why, or undefined when it has no channel at all. */
  unreachable(e?: unknown): void;
  /** The installed app, which decides how a Thread router gets its network. No answer counts as an older app. */
  app(): Promise<PanelApp | undefined>;
  /** Opens the sign-in's window (a pop-up, else a tab); must run inside the click (pop-up blockers). */
  openTab?: (url: string) => Window | null;
  /**
   * Signs in in this tab instead: the panel's own page goes to the panel's sign-in, which brings the browser back to
   * it after Home Assistant (issue 453). Kiln's wizard leaves it out: leaving its page would drop the USB connection.
   */
  signInHere?: () => void;
}

/** What the step screens call: the wizard's Session, or the panel page's own controller. */
export interface SetupSteps {
  /** The device has a touchscreen; without one (false), no step offers "do it on the panel". Unset: it has. */
  readonly touch?: boolean;
  /** The device as the steps name it (its frame's `the`); unset: "the panel". */
  readonly the?: string;
  /** Runs a button's work, one at a time. */
  click(name: string, run: () => Promise<void> | void): Promise<void>;
  /** The Home Assistant address as the person typed it, shown again if they come back to the step. */
  haAddress?: string;
  /** The Panes switches the person changed, by id, kept if the step's screen goes and comes back (pairing again). */
  panesDraft?: PaneChanges;
  /** Unsaved dashboard and display mode choices, kept across Back navigation until saved. */
  dashboardDraft?: { dashboard?: string; engine?: DashboardEngine };
  dashboardVisible?(first: number): void;
  /** Changes when a step has to start over from what the panel has now (its screen's `key`). */
  readonly fresh?: number;
  signIn(url: string): void;
  saveHa(url: string, dashboard?: string, engine?: DashboardEngine): Promise<void>;
  /** Skip the sign-in (the panel asks for it on its own screen): keeps a valid address, then moves on. */
  skipHa(url: string): Promise<void>;
  /** The Panes step, when the app offers it; else on to the radio. */
  panes(): Promise<void>;
  /** Continue on Panes, with the cards that were changed: on or off, by id. Every other pane is left alone. */
  applyPanes(changed: PaneChanges): Promise<void>;
  radio(): Promise<void>;
  applyRadio(mode: string): Promise<void>;
  /** Not now: the step is answered, and the radio stays as it is. */
  answerRadio(): Promise<void>;
  /** Ends setup; a promise keeps the button that ran it busy until it settles. */
  finish(): void | Promise<void>;
}

/** What the Wi-Fi step calls: the wizard's Session (Improv Serial over USB), or the panel page's controller. */
export interface WifiSteps {
  /** As SetupSteps `touch`. */
  readonly touch?: boolean;
  /** As SetupSteps `the`. */
  readonly the?: string;
  click(name: string, run: () => Promise<void> | void): Promise<void>;
  /** The step from the start (Try again). */
  wifi(): Promise<void>;
  /** Looks for networks again ("Use another network"). */
  scanWifi(): Promise<void>;
  /** Sends the network ("" for an open one). */
  joinWifi(ssid: string, psk: string): Promise<void>;
  /** On to Home Assistant: Continue, or skip Wi-Fi. */
  homeAssistant(): Promise<void>;
}

/**
 * The panel's page once the network is sent: the join closes the panel's setup Wi-Fi, and this page's connection with
 * it, within moments, so this is the page's last word (issue 460).
 */
export const joinNote = (ssid: string) => t('wifi.lan.joinNote', { ssid });

/** Done's look at the panel: how often it reads, and how many tries (a second each) an app that restarts gets. */
const FOLLOW_MS = 5000, FOLLOW_TRIES = 60;
/** How often Off is asked of an agent that gave up, which looks every 3 s, and until when: one answer can take the panel 10 s. */
const OFF_EVERY_MS = 1000, OFF_FOR_MS = 12_000;

/** How long after a join the page asks whether the panel is still on its setup Wi-Fi (the join didn't happen). */
export const JOIN_CHECK_MS = 45_000;

/** The panel answered [JOIN_CHECK_MS] after a join: its setup Wi-Fi is still up, so it didn't join. */
export const stillOnHotspot = (ssid: string) => t('wifi.lan.stillOnHotspot', { ssid });

/** Inspect what was pasted before URL normalizes away dot segments and empty query or fragment markers. */
function serverError(url: string): string | undefined {
  const parts = /^https?:\/\/[^/?#\\]+(.*)$/i.exec(url);
  if (!validHaUrl(url) || !parts || url.includes('\\')) return t('ha.error.typeAddress');
  if (parts[1] && parts[1] !== '/') return t('ha.error.serverAddress', { address: new URL(url).origin });
}

/**
 * The address to send for what was typed. In full: that one. Without http:// or https://: where the panel's own field
 * would look ([candidates]). That field asks each address in turn. This page can't (the panel only saves what it is sent,
 * and the page may connect to nothing else), so it takes the one of them the panel has found or uses already, else the first.
 */
export function readAddress(typed: string, ha?: Pick<SetupState['ha'], 'url' | 'discovered'>): { url: string; error?: undefined } | { url?: undefined; error: string } {
  const text = typed.trim();
  if (/^https?:\/\//i.test(text)) {
    const error = serverError(text);
    return error ? { error } : { url: text };
  }
  const tries = candidates(text);
  const first = tries.at(0);
  const part = serverPart(text);
  if (!first) return { error: t('ha.error.typeAddress') };
  if (part) return { error: t('ha.error.serverAddress', { address: part }) };
  return { url: [ha?.url, ha?.discovered].map(homeOrigin).find((known) => known && tries.includes(known)) ?? first };
}
const hasDashboardChoice = (ha: SetupState['ha']) => !!ha.engine || (ha.dashboards?.length ?? 0) > 1;
// The panel returns haBase (an origin), even if the saved dashboard URL had a path.
const homeOrigin = (url?: string) => url && validHaUrl(url) ? new URL(url).origin : url;

// The radio's status text, as the app reads it (RadioStep.classify). Neither: it is still starting, or doesn't say.
const radioFailed = (r: SetupState['radio']) => /^\s*error|needs the root helper/.test(r.status);
/**
 * The frame's agent gave up on the role and put the vendor's Zigbee back. Some do nothing for the same role again until they
 * have seen another one (zr_give_up in glassworks_radio.sh). Nothing of the role runs any more.
 */
const radioGaveUp = (r: SetupState['radio']) => radioFailed(r) && /; stock Zig/.test(r.status);
const radioWorks = (r: SetupState['radio']) => !radioFailed(r) && ((r.mode === 'off' && /^\s*Off/.test(r.status)) ||
  (/^\s*ok (?!.*\(wanted)/.test(r.status) && r.options.some(o => o.id === r.mode && r.status.includes(o.label))));

/** The radio's status in the person's language where this page knows it, else as the panel says it. */
const radioSaid = (status: string) => /^\s*Off\b/.test(status) ? t('radio.state.off') : status;
const radioNote = (r: SetupState['radio']) => t('radio.status', { status: radioWorks(r) && r.mode !== 'off' ? t('radio.state.on') : radioSaid(r.status) }, ['status']);

/** Why something failed, for the screen: the panel's own words, or that it didn't answer. */
export const why = (e: unknown) => e instanceof NoAnswer || e instanceof NotSent ? t('setup.noAnswer') : panelSaid((e as Error).message);

export class ChannelSetup {
  private typed?: string;
  get haAddress() { return this.typed; }
  set haAddress(value: string | undefined) {
    this.typed = value;
    const s = this.d.phase();
    if (s.phase === 'ha' && s.error) this.d.show({ ...s, error: undefined });
  }
  panesDraft?: PaneChanges;
  dashboardDraft?: { dashboard?: string; engine?: DashboardEngine };
  /** The panel's address on Wi-Fi, from the last state it sent. */
  ip?: string;
  /** The panel's state as it said it last, after the channel is closed too. */
  get last(): SetupState | undefined { return this.channel?.state ?? this.said; }
  private said?: SetupState;
  private channel?: SetupChannel;
  private haTimer?: ReturnType<typeof setInterval>;
  private joinTimer?: ReturnType<typeof setTimeout>;
  /** Watches Kiln's sign-in window: one closed without a sign-in gives Sign in back. */
  private windowTimer?: ReturnType<typeof setInterval>;
  /** Counts close()s: an open that close() overtook is closed, never kept or shown. */
  private gen = 0;
  /** Counts the times a dropped connection sent the person back to what the panel has: the step starts over from there. */
  fresh = 0;
  /** The last radio request got no answer. */
  private radioDropped = false;
  /** Counts what the person asked for: a step opened, or a choice made. A write from an earlier turn is abandoned. */
  private turn = 0;

  constructor(private readonly d: ChannelSetupDeps) {}

  /** [why], with what it leaves out in the log. */
  private why(e: unknown): string {
    const said = why(e);
    if (e instanceof Error && said !== e.message) this.d.note?.(`Set-up: ${e.message}`);
    return said;
  }

  /** The open channel, opened now if it isn't; undefined when the panel has none. */
  async connect(tries = 5): Promise<SetupChannel | undefined> {
    if (this.channel) return this.channel;
    const g = this.gen;
    const c = await this.d.open(tries, () => g === this.gen);
    if (g !== this.gen) { void c?.close().catch(() => {}); return undefined; }
    this.channel ??= c;
    return this.channel;
  }

  /**
   * Runs a request. Saving a new Home Assistant address can restart the app, so when the panel doesn't answer,
   * reconnect once and retry. A refusal is an answer: it goes straight to the step (over the LAN, a second
   * WebSocket would only hear "pair first" again). A request no longer [wanted] isn't sent again.
   */
  async request<T>(
    f: (c: SetupChannel) => Promise<T>,
    retry: (c: SetupChannel, first: unknown) => Promise<T> = f,
    wanted = () => true,
  ): Promise<T> {
    const g = this.gen;
    try {
      return await f(this.channel!);
    } catch (first) {
      if (first instanceof Refused || g !== this.gen || !wanted()) throw first;
      const old = this.channel;
      const again = await this.d.open(15, () => g === this.gen);
      if (g !== this.gen) { void again?.close().catch(() => {}); throw first; }
      if (!again) throw first;
      if (old?.onState) again.onState = old.onState;
      void old?.close().catch(() => {});
      this.channel = again;
      if (!wanted()) throw first;
      return retry(again, first);
    }
  }

  /** Starts a turn on the step on screen: still wanted until the person asks for something else or leaves. */
  private begin(phase: Setup['phase']): () => boolean {
    const mine = ++this.turn;
    const g = this.gen;
    return () => mine === this.turn && g === this.gen && this.d.here() && this.d.phase().phase === phase;
  }

  /**
   * Saves a choice. When the connection drops first, Kiln neither guesses whether the panel got it nor sends it again:
   * the step stays, with what the panel has now, and pressing its button is a new request. `asks` says so. Undefined:
   * the panel shows beyond doubt that this step is done.
   */
  private save(write: (c: SetupChannel) => Promise<SetupState>, wanted: () => boolean, asks: (now: SetupState) => string | undefined): Promise<SetupState> {
    return this.request(write, async (again, first) => {
      const now = again.state ?? await again.getState(); // both openers read the state before they return
      if (!wanted()) throw first;
      const ask = asks(now);
      if (ask === undefined) return now;
      throw new Error(ask);
    }, wanted);
  }

  private setAddress(url: string, wanted: () => boolean) {
    // The address typed stays in its field, so the message has the panel's.
    return this.save(c => c.setHa(url), wanted, ({ ha }) => homeOrigin(ha.url) === homeOrigin(url) ? undefined
      : ha.url ? t('setup.droppedAddress', { address: ha.url }) : t('setup.droppedNoAddress'));
  }

  /** The panel's setup state now, or undefined when it can't say. Keeps its address. */
  async state(): Promise<SetupState | undefined> {
    if (!(await this.connect())) return undefined;
    const st = await this.request((x) => x.getState()).catch(() => undefined);
    if (st?.ip) this.ip = st.ip;
    if (st) this.offers(st);
    return st;
  }

  private offers(st: SetupState): void {
    this.d.offered?.({ panes: !!st.panes?.length, shards: !!st.shards?.length, dashboard: st.ha.signedIn && !!st.ha.engine });
  }

  /**
   * Opens pairing over the LAN for 30 minutes (`pairing.arm`, #34) on the channel already open, and answers with the
   * panel's state as it replied: its address now. Undefined when there is no channel, or the app doesn't have it (an
   * older app answers "Unknown request"): then it has no setup page either.
   */
  async armPairing(): Promise<SetupState | undefined> {
    if (!this.channel) return undefined;
    return this.channel.armPairing().catch(() => undefined);
  }

  /** Stops the poll and lets the channel go; the next step opens it again. */
  close(): void {
    this.gen++;
    clearInterval(this.haTimer);
    clearTimeout(this.joinTimer);
    clearInterval(this.windowTimer);
    clearTimeout(this.followTimer);
    this.said = this.last;
    void this.channel?.close().catch(() => {});
    this.channel = undefined;
  }

  private followTimer?: ReturnType<typeof setTimeout>;
  /**
   * After set-up: gives `on` the panel's state now, and each change, until it answers false, close() is called, or the panel
   * stops answering. Reads only. The app pushes its changes; the read in between notices a restart, and connects again.
   */
  async follow(on: (st: SetupState) => boolean): Promise<void> {
    const c = await this.connect(FOLLOW_TRIES);
    if (!c) return;
    const g = this.gen;
    const see = (st: SetupState) => { if (g === this.gen && !on(st)) this.close(); };
    c.onState = see;
    if (c.state) see(c.state);
    // a set-up step that opens meanwhile takes the channel over, and this ends
    const mine = () => g === this.gen && this.channel?.onState === see;
    const next = () => {
      if (!mine()) return;
      this.followTimer = setTimeout(() => { if (mine()) void this.request((x) => x.getState()).then(next, () => { if (mine()) this.close(); }); }, FOLLOW_MS);
    };
    next();
  }

  private haState(s: SetupState, extra: { note?: string; error?: string; busy?: boolean; signingIn?: boolean } = {}) {
    this.ip = s.ip ?? this.ip;
    this.offers(s);
    this.d.show({ phase: 'ha', ha: s.ha, ...extra });
  }

  dashboardVisible(first: number): void {
    // Best effort only. Never hold up a save, trigger a reconnect or show an error for a sketch.
    void this.channel?.getState(first).catch(() => {});
  }

  /** Home Assistant: the address (what the panel found), sign-in on the panel's own page. */
  async homeAssistant(note?: string): Promise<void> {
    if (this.d.has?.('home-assistant') === false) return this.shards();
    this.turn++;
    const g = this.gen;
    const c = await this.connect();
    if (g !== this.gen) return;
    const now = c?.state;
    if (!c || !now) { this.d.unreachable(); return; } // not Done: nothing says the panel is set up
    c.onState = (s) => {
      const cur = this.d.phase();
      // a state that comes once set-up is over (Done, another screen) changes nothing
      if (cur.phase !== 'ha' || !this.d.here()) return;
      // A sign-in this page started has finished in its own window: stay for a dashboard or engine choice, else move on with no click.
      if (cur.signingIn && s.ha.signedIn) {
        this.haState(s);
        if (!hasDashboardChoice(s.ha)) void this.shards();
        return;
      }
      // What the note said of signing in is over once the panel is signed in.
      this.haState(s, { note: s.ha.signedIn && !cur.ha.signedIn ? undefined : cur.note, signingIn: cur.signingIn, busy: cur.busy, error: cur.error });
    };
    this.haState(now, { note });
    clearInterval(this.haTimer);
    this.haTimer = setInterval(() => {
      if (!this.d.here() || this.d.phase().phase !== 'ha') { clearInterval(this.haTimer); return; }
      void this.request((x) => x.getState()).catch(() => {});
    }, 3000);
  }

  /**
   * Wi-Fi over the channel: the panel's own page, reached on its setup hotspot (issue 197). A panel already on a network,
   * or an app that doesn't say, goes on to Home Assistant: the panel refuses a join while it is on a network.
   */
  async wifi(): Promise<void> {
    const g = this.gen;
    const c = await this.connect();
    if (g !== this.gen) return;
    if (!c) { this.d.unreachable(); return; }
    const st = c.state;
    if (!st) { this.d.unreachable(); return; }
    if (st.online === false) return this.scanWifi();
    if (!st.ha.signedIn) return this.homeAssistant();
    // Dashboard and pane values can be defaults. Neither tells us whether
    // the person answered that step. Only the radio has an explicit answer.
    if (!hasDashboardChoice(st.ha) && !st.panes?.length) {
      if (st.radio?.answered === false) return this.radio();
      if (st.radio?.answered && st.radio.mode !== 'off') {
        // The panel calls a stored mode answered, also one that failed.
        if (!radioWorks(st.radio)) return this.radio();
        const plan = await this.followUp(st, st.radio.mode);
        if (g !== this.gen || !this.d.here()) return;
        if (plan) { this.d.show({ phase: 'radio-next', plan }); return; }
      }
    }
    return this.homeAssistant(t('lan.alreadySignedIn'));
  }

  /** The networks the panel sees, from a fresh scan. */
  async scanWifi(): Promise<void> {
    const looking = { phase: 'wifi' as const, over: 'lan' as const, status: t('wifi.looking', { the: this.d.the ?? DEFAULT_PANEL }) };
    this.d.show(looking);
    let networks: WifiNetwork[] = [];
    try { networks = await this.request((x) => x.scanWifi()); } catch (e) {
      if (!(e instanceof Refused)) { this.d.unreachable(e); return; }
      if (e.message === NOT_PAIRED) { this.d.show({ ...looking, status: e.message }); return; }
    }
    if (!this.d.here() || this.d.phase().phase !== 'wifi') return;
    this.d.show({ ...looking, networks, status: networks.length ? t('wifi.inRange', { count: networks.length }) : t('wifi.noneFound') });
  }

  /**
   * Sends the network. The panel answers, then joins: on its setup hotspot that closes this page's connection, so the
   * page doesn't wait for the outcome, and a connection that drops right after sending counts as sent.
   */
  async joinWifi(ssid: string, psk: string): Promise<void> {
    const s = this.d.phase();
    if (s.phase !== 'wifi') return;
    if (!ssid) return; // the form asks for it (Wifi)
    this.d.show({ ...s, joining: { ssid, step: 'sent' } });
    try {
      await this.channel!.joinWifi(ssid, psk);
    } catch (e) {
      if (e instanceof Refused) { this.d.show({ ...s, joining: { ssid, step: 'err', error: panelSaid(e.message) } }); return; }
      // Never written: the panel has nothing, so this is an error to try again from, not a join under way.
      if (e instanceof NotSent) { this.d.show({ ...s, joining: { ssid, step: 'err', unsent: true, error: t('wifi.error.notSent') } }); return; }
      // Written, but no answer: the panel may have closed its hotspot as it joined
    }
    this.d.show({ ...s, joining: { ssid, step: 'join' }, joinNote: joinNote(ssid) });
    // The channel stays open: if the panel still answers a while later, its setup Wi-Fi never closed and the join
    // didn't happen, and the page says so with Try again instead of "Joining…" forever (issue 418 verifier).
    const g = this.gen;
    clearTimeout(this.joinTimer);
    this.joinTimer = setTimeout(() => void this.checkJoin(ssid, g), JOIN_CHECK_MS);
  }

  /** [JOIN_CHECK_MS] after a join: no answer is the expected way (the panel left), an answer means it didn't join. */
  private async checkJoin(ssid: string, g: number): Promise<void> {
    const waiting = () => {
      const cur = this.d.phase();
      return g === this.gen && this.d.here() && cur.phase === 'wifi' && cur.joining?.step === 'join' && cur.joining.ssid === ssid ? cur : undefined;
    };
    if (!waiting()) return;
    const st = await this.channel?.getState().catch(() => undefined);
    const cur = waiting();
    if (!cur) return;
    if (!st || st.online) { this.close(); return; } // gone (it is joining), or on a network after all
    this.d.show({ ...cur, joinNote: undefined, joining: { ssid, step: 'err', error: stillOnHotspot(ssid) } });
  }

  /**
   * Sign in, once the address is saved: in this tab where [ChannelSetupDeps.signInHere] can, else in a window that
   * opens inside the click (Kiln) and is pointed at the panel's sign-in. That window closes itself at the end, and
   * this page moves on when the panel reports the sign-in ([homeAssistant]'s state).
   */
  signIn(typed: string): void {
    const s = this.d.phase();
    if (s.phase !== 'ha') return;
    const { url, error } = readAddress(typed, this.channel?.state?.ha);
    if (error !== undefined) { this.d.show({ ...s, error }); return; }
    const here = this.d.signInHere;
    const tab = here ? null : (this.d.openTab ?? (() => openSignInWindow()))('about:blank');
    // Nothing opens before the panel has answered: one that lost its power or Wi-Fi takes a while to be given up on.
    this.d.show({ ...s, error: undefined, signingIn: true, note: t('ha.signIn.sending') });
    const opening = () => {
      const cur = this.d.phase();
      if (cur.phase === 'ha') this.d.show({ ...cur, note: here ? t('ha.signIn.here') : t('ha.signIn.window') });
    };
    // The person may have moved on (or the session closed) while the address was saved: then the sign-in is dropped,
    // so it neither saves anything more, nor leaves this page, nor points a window at the panel.
    const wanted = this.begin('ha');
    const still = () => {
      const cur = this.d.phase();
      return wanted() && cur.phase === 'ha' && !!cur.signingIn;
    };
    void (async () => {
      try {
        const known = url === this.channel?.state?.ha.url ? this.channel.state : undefined;
        let st = known ?? await this.setAddress(url, still);
        // Without a link in what the panel said a moment ago, it may have one by now.
        if (known && !here && !st.ha.signinUrl) st = await this.request((x) => x.getState());
        if (!still()) { tab?.close(); return; }
        if (here) { opening(); here(); }
        else {
          // The panel's own page (above) signs in on its own address and needs no `signinUrl`, which the panel leaves
          // out when it has no IPv4 address. Kiln's window needs it: it is Kiln's only way there. A panel that says it's
          // on a network has an IPv6 address alone. An older app doesn't say: then it may as well be offline.
          if (!st.ha.signinUrl) throw new Error(st.online && !st.ip ? t('ha.error.needsIPv4') : t('ha.error.noSignInPage'));
          const to = kilnSignInUrl(st.ha.signinUrl);
          const w = tab ?? window.open(to, '_blank');
          if (!w) throw new Error(t('ha.error.popUpBlocked'));
          if (tab) tab.location.href = to;
          opening();
          this.watchWindow(w);
        }
      } catch (e) {
        tab?.close();
        const cur = this.d.phase();
        if (still() && cur.phase === 'ha') this.d.show({ ...cur, ha: this.channel?.state?.ha ?? cur.ha, note: undefined, signingIn: false, error: this.why(e) });
      }
    })();
  }

  async saveHa(typed: string, dashboard?: string, engine?: DashboardEngine): Promise<void> {
    const s = this.d.phase();
    if (s.phase !== 'ha') return;
    const had = this.channel?.state?.ha;
    // what the panel has already stays as it is, also one this page wouldn't take
    const { url, error } = !typed || typed === had?.url ? { url: typed } : readAddress(typed, had);
    if (url === undefined) { this.d.show({ ...s, error }); return; }
    const wanted = this.begin('ha');
    const stale = () => !wanted();
    const urlChanged = !!url && url !== this.channel?.state?.ha.url;
    const currentDashboard = this.channel?.state?.ha.dashboard ?? 'Default';
    const saveDashboard = !!dashboard && (!!engine || (dashboard !== currentDashboard && dashboard !== 'Custom'));
    if (urlChanged) {
      this.d.show({ ...s, busy: true, error: undefined });
      const failed = (error: string) => {
        if (!stale()) this.d.show({
          // Saving took over from a sign-in that was still waiting: Sign in is there again.
          ...s, ha: this.channel?.state?.ha ?? s.ha, signingIn: false, note: undefined, busy: false, error,
        });
      };
      try { await this.setAddress(url, wanted); } catch (e) { failed(this.why(e)); return; }
      if (stale()) return;
      // A new address starts on the default dashboard. Another one was picked since, somewhere else.
      const picked = this.channel?.state?.ha.dashboard ?? DEFAULT_DASHBOARD;
      if (saveDashboard && ![DEFAULT_DASHBOARD, dashboard].includes(picked)) { this.fresh++; failed(t('setup.otherDashboard')); return; }
    }
    if (saveDashboard && (!urlChanged || this.channel?.state?.ha.dashboards?.includes(dashboard))) {
      const cur = this.d.phase();
      if (cur.phase === 'ha') this.d.show({ ...cur, busy: true, error: undefined });
      try {
        await this.save(c => c.setDashboard(dashboard, engine), wanted, () => {
          this.fresh++;
          this.dashboardDraft = undefined;
          return t('setup.dropped');
        });
      } catch (e) {
        const now = this.d.phase();
        if (!stale() && now.phase === 'ha') this.d.show({ ...now, ha: this.channel?.state?.ha ?? now.ha, busy: false, error: this.why(e) });
        return;
      }
      this.dashboardDraft = undefined;
    }
    if (!stale()) await this.shards();
  }

  /**
   * Back on the page from the panel's sign-in (issue 453): on to the step after Home Assistant when the panel is signed in,
   * else Home Assistant again. What the page knew went with the navigation; the panel's state has it.
   */
  /**
   * Sign in waits while Kiln's sign-in window is open. Once it closes (the panel's last page closed it, or the person
   * did), the panel says which: signed in moves on ([homeAssistant]'s state), anything else gives Sign in back.
   */
  private watchWindow(w: Window): void {
    const g = this.gen;
    clearInterval(this.windowTimer);
    this.windowTimer = setInterval(() => {
      const waiting = () => {
        const cur = this.d.phase();
        return g === this.gen && this.d.here() && cur.phase === 'ha' && cur.signingIn ? cur : undefined;
      };
      if (!waiting()) { clearInterval(this.windowTimer); return; }
      if (!w.closed) return;
      clearInterval(this.windowTimer);
      void this.request((x) => x.getState()).catch(() => undefined).then((st) => {
        const cur = waiting();
        if (!cur || st?.ha.signedIn) return;
        this.d.show({ ...cur, signingIn: false, note: t('ha.signIn.closed') });
      });
    }, 1000);
  }

  async afterSignIn(): Promise<void> {
    const g = this.gen;
    const st = await this.state().catch(() => undefined);
    if (g !== this.gen) return; // closed meanwhile: this run is over
    if (st?.ha.signedIn && !hasDashboardChoice(st.ha)) await this.shards();
    else await this.homeAssistant();
  }

  /**
   * Moves on without signing in, with the address saved as Continue would. One somebody typed that is none stays, saying
   * so, instead of going lost; an empty field, or what the panel said by itself, is left for the panel.
   */
  async skipHa(url: string): Promise<void> {
    if (!url || (this.typed === undefined && readAddress(url).error !== undefined)) return this.shards();
    return this.saveHa(url);
  }

  async shards(): Promise<void> {
    if (!this.d.has?.('shards')) return this.panes();
    this.turn++;
    const g = this.gen;
    const stale = () => g !== this.gen || !this.d.here();
    if (!(await this.connect())) { if (!stale()) this.d.unreachable(); return; }
    let st: SetupState;
    try {
      st = await this.request((x) => x.getState());
    } catch (e) {
      if (!stale()) this.d.unreachable(e);
      return;
    }
    if (stale()) return;
    this.ip = st.ip ?? this.ip;
    this.offers(st);
    if (!st.shards?.length) return this.panes();
    this.d.show({ phase: 'shards', shards: st.shards });
  }

  async installShards(ids: readonly string[]): Promise<void> {
    const s = this.d.phase();
    if (s.phase !== 'shards' || s.busy) return;
    if (!ids.length) return this.panes();
    const g = this.gen;
    const stale = () => g !== this.gen || !this.d.here() || this.d.phase().phase !== 'shards';
    let shards = s.shards;
    this.d.show({ phase: 'shards', shards, busy: true, error: undefined });
    try {
      // A lost reply may mean the install succeeded. Refresh on retry instead of replaying it automatically.
      if (s.error) {
        const st = await this.request((x) => x.getState());
        if (stale()) return;
        this.offers(st);
        shards = st.shards ?? [];
        ids = ids.filter((id) => shards.some((card) => card.id === id));
        if (!shards.length) { await this.panes(); return; }
        this.d.show({ phase: 'shards', shards, busy: true, error: undefined });
      }
      if (ids.length) {
        const channel = this.channel ?? await this.connect();
        if (stale()) return;
        if (!channel) { this.d.unreachable(); return; }
        const st = await channel.installShards(ids);
        if (stale()) return;
        this.offers(st);
      }
    } catch (e) {
      if (!stale()) this.d.show({ phase: 'shards', shards, busy: false, error: this.why(e) });
      return;
    }
    await this.panes();
  }

  /**
   * The Panes step: a switch per card the app offers, as the panel's own Panes step has (issue 621). An app whose
   * state has no `panes` has no such step: on to the radio, as before.
   */
  async panes(): Promise<void> {
    if (this.d.has?.('panes') === false) return this.radio();
    this.turn++;
    // the state the channel has, if it has one: an app without the step (every app today) asks nothing more here
    const known = this.channel?.state;
    if (known && !known.panes?.length) { await this.radio(); return; }
    const g = this.gen;
    const stale = () => g !== this.gen || !this.d.here();
    if (!(await this.connect())) { if (!stale()) this.d.unreachable(); return; }
    let st: SetupState;
    try {
      st = await this.request((x) => x.getState());
    } catch (e) {
      if (!stale()) this.d.unreachable(e);
      return;
    }
    if (stale()) return;
    this.ip = st.ip ?? this.ip;
    this.offers(st);
    if (!st.panes?.length) { await this.radio(); return; }
    this.d.show({ phase: 'panes', panes: st.panes });
  }

  /** Continue on Panes. The radio's own step follows only while its card is on; a refusal stays on Panes, saying why. */
  async applyPanes(changed: PaneChanges): Promise<void> {
    const s = this.d.phase();
    if (s.phase !== 'panes') return;
    const wanted = this.begin('panes');
    const stale = () => !wanted();
    this.d.show({ ...s, busy: true, error: undefined });
    try {
      await this.save(c => c.changePanes(changed), wanted, () => {
        this.fresh++;
        this.panesDraft = undefined;
        return t('setup.dropped');
      });
    } catch (e) {
      const refused = e instanceof Refused && e.message !== NOT_PAIRED ? changed : s.refused;
      if (!stale()) this.d.show({ ...s, panes: this.channel?.state?.panes ?? s.panes, busy: false, error: this.why(e), refused });
      return;
    }
    if (stale()) return;
    this.panesDraft = undefined; // applied: the app's state says it now
    const radio = s.panes.find((p) => p.id === 'radio');
    if (!radio || (changed.radio ?? radio.on)) { await this.radio(); return; }
    if (changed.radio === false) { await this.d.done(); return; }
    await this.answerRadio(); // left off: as "Not now", so the panel doesn't ask for it again
  }

  /** The radio role. */
  async radio(): Promise<void> {
    this.turn++;
    if (this.d.has?.('radio') === false) { await this.d.done(); return; }
    const g = this.gen;
    // closed (or replaced) while waiting on the panel: that answer, or its failure, is no one's to show
    const stale = () => g !== this.gen || !this.d.here();
    if (!(await this.connect())) { if (!stale()) this.d.unreachable(); return; }
    let st: SetupState;
    try {
      st = await this.request((x) => x.getState());
    } catch (e) {
      if (!stale()) this.d.unreachable(e); // e.g. the app restarted and didn't come back: say so, not "Connecting…" forever
      return;
    }
    if (stale()) return;
    this.ip = st.ip ?? this.ip; // also when setup starts here (#/radio): Done's hand-off needs it
    // A frame without a radio (any Android device) has no radio step: straight to Done.
    if (!st.radio) { await this.d.done(); return; }
    const { mode, helper, status, options } = st.radio;
    // A role that doesn't run is no choice to go on with unasked: it opens as what it is, to try again or turn off.
    const failed = helper && mode !== 'off' && radioFailed(st.radio) && options.some((o) => o.id === mode);
    this.d.show({
      phase: 'radio', radio: st.radio,
      note: helper ? radioNote(st.radio) : t('radio.onlyOff'),
      ...(failed ? { failed: mode, error: panelSaid(status) } : {}),
    });
  }

  async answerRadio(): Promise<void> {
    const s = this.d.phase();
    if (s.phase !== 'radio' && s.phase !== 'panes') return;
    const wanted = this.begin(s.phase);
    this.d.show({ ...s, busy: true, error: undefined });
    try {
      await this.request((c) => c.answerRadio(), undefined, wanted);
    } catch (e) {
      if (!wanted()) return;
      if (e instanceof Refused && e.message === NOT_PAIRED) { this.d.show({ ...s, busy: false, error: e.message }); return; }
      // Nothing was to change, so nothing keeps them here: the panel asks on its own screen.
      this.why(e); // for the log
    }
    if (wanted()) await this.d.done();
  }

  async applyRadio(mode: string): Promise<void> {
    const s = this.d.phase();
    if (s.phase !== 'radio') return;
    let now = this.channel?.state;
    if (!now) { this.d.unreachable(); return; }
    const was = now.radio;
    // Its agent went away while the page was open: there is no radio to ask, and the page starts over with what's left.
    if (!was.helper && mode !== 'off') {
      this.fresh++;
      this.d.show({ phase: 'radio', radio: was, note: t('radio.onlyOff') });
      return;
    }
    // The role this page showed, and somebody chose another one meanwhile (on the panel, in Home Assistant): nobody asked for
    // the old one back. The page shows the new one.
    if (mode === s.radio.mode && mode !== was.mode) {
      this.d.show({ phase: 'radio', radio: was, note: radioNote(was) });
      return;
    }
    // the answer can come after the person has moved on (Done, another route): then it changes nothing here
    const wanted = this.begin('radio');
    const stale = () => !wanted();
    // keeping the mode still answers the panel's radio step; an app that
    // doesn't say whether it's answered restarts the radio on a same-mode request, so it's left alone. A mode that
    // doesn't work is asked for again: the panel stored it, and calls that answered.
    // After a dropped connection the state doesn't say whether this step is done, so the person's press always counts.
    if (this.radioDropped || mode !== was.mode || (was.answered === undefined ? radioFailed(was) : !was.answered || !radioWorks(was))) {
      this.d.show({ ...s, busy: true, note: mode !== was.mode ? t('radio.switching') : s.note, error: undefined, failed: undefined });
      try {
        // A role that works is kept by answering the step, not by asking for it again.
        const keep = !this.radioDropped && mode !== 'off' && mode === was.mode && radioWorks(was);
        now = await this.save(c => keep ? c.answerRadio() : !radioGaveUp(was) ? c.setRadio(mode)
          : mode === 'off' ? this.offSeen(c) : this.startAgain(c, mode), wanted, ({ radio }) => {
          this.fresh++;
          this.radioDropped = true;
          return t('setup.droppedRadio', { status: radioSaid(radio?.status ?? '') }, ['status']);
        });
        this.radioDropped = false;
        if (stale()) return;
        this.d.show({ ...s, radio: now.radio, busy: false, note: radioNote(now.radio), failed: undefined });
      } catch (e) {
        // A no carries no state, and the panel may have stored the mode: its state follows in a message of its own.
        if (e instanceof Refused) await this.channel?.getState().catch(() => undefined);
        if (stale()) return;
        const radio = this.channel?.state?.radio ?? s.radio;
        const failed = (e instanceof Refused ? e.message !== NOT_PAIRED : radioFailed(radio)) ? mode : undefined;
        this.d.show({ ...s, radio, busy: false, error: this.why(e), failed });
        return;
      }
    }
    const plan = await this.followUp(now, mode);
    if (stale()) return;
    if (plan) { this.d.show({ phase: 'radio-next', plan }); return; }
    await this.d.done();
  }

  /**
   * Off where the agent gave up ([radioGaveUp]). It looks every 3 s, and until then the panel reads the old error and answers
   * with that. Asking again makes the panel look again, and tells this agent nothing new.
   */
  private async offSeen(c: SetupChannel): Promise<SetupState> {
    const until = Date.now() + OFF_FOR_MS;
    for (;;) {
      try { return await c.setRadio('off'); } catch (e) { if (!(e instanceof Refused) || e.message === NOT_PAIRED || Date.now() > until) throw e; }
      await new Promise((r) => setTimeout(r, OFF_EVERY_MS));
    }
  }

  /**
   * Try again where the agent gave up: Off first, and the role once the agent has seen that. A connection that drops in
   * between leaves the radio off, as it is then anyway, and the page asks.
   */
  private async startAgain(c: SetupChannel, mode: string): Promise<SetupState> {
    await this.offSeen(c).catch((e: unknown) => { if (!(e instanceof Refused) || e.message === NOT_PAIRED) throw e; });
    return c.setRadio(mode);
  }

  private async followUp(st: SetupState, mode: string) {
    const app = mode === 'thread_router' ? await this.d.app().catch(() => undefined) : undefined;
    return radioPlan(mode, st.ip ?? this.ip, st.ha.url ?? '', st.radio.allowed, app ?? {});
  }
}
