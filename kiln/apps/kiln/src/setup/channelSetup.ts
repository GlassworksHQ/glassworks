// The setup steps that run over the app's setup channel: Home Assistant (the address, sign-in on the
// panel's own page) and the radio role. The same code whether the channel comes over USB (Kiln's wizard,
// through adb) or the LAN (the panel's own page, #34): only `open` differs.
import { DEFAULT_DASHBOARD, type DashboardEngine, kilnSignInUrl, NOT_PAIRED, NotSent, openSignInWindow, Refused, validHaUrl, type SetupChannel, type SetupState, type WifiNetwork } from '@glassworks/setup-channel';
import type { Setup, SetupOffers } from '../wizard/state';
import { setupText as t } from '../i18n/setup';
import { radioPlan, type PanelApp } from './radioPlan';

export interface ChannelSetupDeps {
  /** Opens the app's setup channel, trying `tries` times; undefined when the panel has none (an older app). */
  open(tries: number): Promise<SetupChannel | undefined>;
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
  /** The Panes switches as the person set them, kept if the step's screen goes and comes back (pairing again). */
  panesDraft?: Record<string, boolean>;
  /** Unsaved dashboard and display mode choices, kept across Back navigation until saved. */
  dashboardDraft?: { dashboard?: string; engine?: DashboardEngine };
  dashboardVisible?(first: number): void;
  signIn(url: string): void;
  saveHa(url: string, dashboard?: string, engine?: DashboardEngine): Promise<void>;
  /** Skip the sign-in (the panel asks for it on its own screen): keeps a valid address, then moves on. */
  skipHa(url: string): Promise<void>;
  /** The Panes step, when the app offers it; else on to the radio. */
  panes(): Promise<void>;
  /** Continue on Panes: the cards whose ids are in `on` on, every other off. */
  applyPanes(on: readonly string[]): Promise<void>;
  radio(): Promise<void>;
  applyRadio(mode: string): Promise<void>;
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

/** How long after a join the page asks whether the panel is still on its setup Wi-Fi (the join didn't happen). */
export const JOIN_CHECK_MS = 45_000;

/** The panel answered [JOIN_CHECK_MS] after a join: its setup Wi-Fi is still up, so it didn't join. */
export const stillOnHotspot = (ssid: string) => t('wifi.lan.stillOnHotspot', { ssid });

/** Inspect what was pasted before URL normalizes away dot segments and empty query or fragment markers. */
function serverError(url: string): string | undefined {
  const parts = /^https?:\/\/[^/?#\\]+(.*)$/i.exec(url);
  if (!validHaUrl(url) || !parts || url.includes('\\')) return t('ha.error.notAnAddress');
  if (parts[1] && parts[1] !== '/') return t('ha.error.serverAddress', { address: new URL(url).origin });
}
const hasDashboardChoice = (ha: SetupState['ha']) => !!ha.engine || (ha.dashboards?.length ?? 0) > 1;
// The panel returns haBase (an origin), even if the saved dashboard URL had a path. A name's trailing dot changes nothing.
const homeOrigin = (url?: string) => url && validHaUrl(url) ? new URL(url).origin.replace(/\.(?=:\d+$|$)/, '') : url;
const homeOf = (url?: string) => url && validHaUrl(url) ? new URL(homeOrigin(url)!) : undefined;
const isLocalName = (u?: URL) => !!u?.hostname.endsWith('.local');

/**
 * The panel uses [url] now. Android before 12 can't look up a `.local` name: the panel then answers with the address it
 * found Home Assistant at, on the name's own port (the app's LocalName). Never for https, whose certificate has the name.
 * An address the panel had [before] says nothing: Android 12 and later keep the name, so the save may not have arrived.
 */
function usesAddress(ha: SetupState['ha'], before: SetupState['ha'], url: string): boolean {
  if (homeOrigin(ha.url) === homeOrigin(url)) return true;
  const asked = homeOf(url);
  const now = homeOf(ha.url);
  if (!asked || !now || now.origin === homeOrigin(before.url)) return false;
  if (asked.protocol !== 'http:' || now.protocol !== 'http:' || asked.port !== now.port) return false;
  if (!isLocalName(asked) || isLocalName(now)) return false;
  // This panel showed a name although it had an address for it: its Android keeps names.
  const had = homeOf(before.url);
  const knew = homeOf(before.discovered);
  if (had?.protocol === 'http:' && isLocalName(had) && knew && !isLocalName(knew)) return false;
  // `discovered` leaves out an address someone typed, which the panel uses for the name all the same.
  const found = homeOf(ha.discovered);
  return !found || found.hostname === now.hostname;
}

/** How the panel's radio is doing, from its status text (the app's RadioStep.classify). */
function radioResult({ mode, status }: SetupState['radio']): 'ok' | 'failed' | 'applying' {
  if (/^\s*error|needs the root helper/.test(status)) return 'failed';
  if (mode === 'off' && /^\s*Off/.test(status)) return 'ok';
  return /^\s*ok (?!.*\(wanted)/.test(status) ? 'ok' : 'applying';
}

/** How long the panel itself waits for the radio to say how a new mode went (RADIO_FOLLOW_MS). */
const RADIO_FOLLOW_S = 10;

/** A save that is sent again only when that can't undo anything (ChannelSetup.save). */
interface Save {
  write: (c: SetupChannel) => Promise<SetupState>;
  /** The panel has what was asked. */
  applied: (s: SetupState) => boolean;
  /** What the write replaces, to see whether it changed meanwhile. */
  value: (s: SetupState) => string;
  /** Still the last thing the person asked for on its step. */
  wanted: () => boolean;
  /** The write also answers a step, which the state doesn't tell. Sending the values already there again is harmless. */
  answers?: boolean;
  /** The state to judge by. Defaults to the one the new channel opened with. */
  read?: (c: SetupChannel) => Promise<SetupState>;
}

export class ChannelSetup {
  private typed?: string;
  get haAddress() { return this.typed; }
  set haAddress(value: string | undefined) {
    this.typed = value;
    const s = this.d.phase();
    if (s.phase === 'ha' && s.error) this.d.show({ ...s, error: undefined });
  }
  panesDraft?: Record<string, boolean>;
  dashboardDraft?: { dashboard?: string; engine?: DashboardEngine };
  /** The panel's address on Wi-Fi, from the last state it sent. */
  ip?: string;
  private channel?: SetupChannel;
  private haTimer?: ReturnType<typeof setInterval>;
  private joinTimer?: ReturnType<typeof setTimeout>;
  /** Watches Kiln's sign-in window: one closed without a sign-in gives Sign in back. */
  private windowTimer?: ReturnType<typeof setInterval>;
  /** Counts close()s: an open that close() overtook is closed, never kept or shown. */
  private gen = 0;
  /** Counts what the person asked for: a step opened, or a choice made. A write from an earlier turn is abandoned. */
  private turn = 0;

  constructor(private readonly d: ChannelSetupDeps) {}

  /** The open channel, opened now if it isn't; undefined when the panel has none. */
  async connect(tries = 5): Promise<SetupChannel | undefined> {
    if (this.channel) return this.channel;
    const g = this.gen;
    const c = await this.d.open(tries);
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
      const again = await this.d.open(15);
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

  // Both openers read state before returning the new channel. Only replay a
  // missing save if the setting still has its value from before the request.
  private save({ write, applied, value, wanted, answers, read }: Save) {
    const before = value(this.channel!.state!);
    return this.request(write, async (again, first) => {
      const now = read ? await read(again) : again.state ?? await again.getState();
      if (!wanted()) throw first;
      if (value(now) !== before) {
        if (!applied(now)) throw new Error(t('setup.changedElsewhere'));
        // Ours arrived, or someone made the same choice. If ours surely didn't, it may still have a step to answer.
        if (!answers || !(first instanceof NotSent)) return now;
      }
      return write(again);
    }, wanted);
  }

  private setAddress(url: string, wanted: () => boolean) {
    const before = this.channel!.state!.ha;
    return this.save({
      write: c => c.setHa(url),
      applied: s => usesAddress(s.ha, before, url),
      // It replaces the dashboard too: the panel keeps both in one setting.
      value: s => JSON.stringify([homeOrigin(s.ha.url), s.ha.dashboard ?? DEFAULT_DASHBOARD]),
      wanted,
    });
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
    void this.channel?.close().catch(() => {});
    this.channel = undefined;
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
    if (!c) return await this.d.done(); // older app: the panel's own setup does the rest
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
    this.haState(c.state!, { note });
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
    const st = c.state!;
    if (st.online === false) return this.scanWifi();
    if (!st.ha.signedIn) return this.homeAssistant();
    // Dashboard and pane values can be defaults. Neither tells us whether
    // the person answered that step. Only the radio has an explicit answer.
    if (!hasDashboardChoice(st.ha) && !st.panes?.length) {
      if (st.radio?.answered === false) return this.radio();
      if (st.radio?.answered && st.radio.mode !== 'off') {
        // The panel calls a stored mode answered, also one that failed.
        if (radioResult(st.radio) === 'failed') return this.radio();
        const plan = await this.followUp(st, st.radio.mode);
        if (g !== this.gen || !this.d.here()) return;
        if (plan) { this.d.show({ phase: 'radio-next', plan }); return; }
      }
    }
    return this.homeAssistant(t('lan.alreadySignedIn'));
  }

  /** The networks the panel sees, from a fresh scan. */
  async scanWifi(): Promise<void> {
    const looking = { phase: 'wifi' as const, over: 'lan' as const, status: t('wifi.looking') };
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
    if (!ssid) { this.d.show({ ...s, joining: { ssid, step: 'err', error: t('wifi.error.noNetwork') } }); return; }
    this.d.show({ ...s, joining: { ssid, step: 'sent' } });
    try {
      await this.channel!.joinWifi(ssid, psk);
    } catch (e) {
      if (e instanceof Refused) { this.d.show({ ...s, joining: { ssid, step: 'err', error: e.message } }); return; }
      // Never written: the panel has nothing, so this is an error to try again from, not a join under way.
      if (e instanceof NotSent) { this.d.show({ ...s, joining: { ssid, step: 'err', error: t('wifi.error.notSent') } }); return; }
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
  signIn(url: string): void {
    const s = this.d.phase();
    if (s.phase !== 'ha') return;
    const error = serverError(url);
    if (error) { this.d.show({ ...s, error }); return; }
    const here = this.d.signInHere;
    const tab = here ? null : (this.d.openTab ?? (() => openSignInWindow()))('about:blank');
    const note = here ? t('ha.signIn.here') : t('ha.signIn.window');
    this.d.show({ ...s, error: undefined, signingIn: true, note });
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
        if (here) here();
        else {
          // The panel's own page (above) signs in on its own address and needs no `signinUrl`, which the panel leaves
          // out when it has no IPv4 address. Kiln's window needs it: it is Kiln's only way there. A panel that says it's
          // on a network has an IPv6 address alone. An older app doesn't say: then it may as well be offline.
          if (!st.ha.signinUrl) throw new Error(st.online && !st.ip ? t('ha.error.needsIPv4') : t('ha.error.noSignInPage'));
          const to = kilnSignInUrl(st.ha.signinUrl);
          const w = tab ?? window.open(to, '_blank');
          if (!w) throw new Error(t('ha.error.popUpBlocked'));
          if (tab) tab.location.href = to;
          this.watchWindow(w);
        }
      } catch (e) {
        tab?.close();
        const cur = this.d.phase();
        if (still() && cur.phase === 'ha') this.d.show({ ...cur, note: undefined, signingIn: false, error: (e as Error).message });
      }
    })();
  }

  async saveHa(url: string, dashboard?: string, engine?: DashboardEngine): Promise<void> {
    const s = this.d.phase();
    if (s.phase !== 'ha') return;
    const wanted = this.begin('ha');
    const stale = () => !wanted();
    const urlChanged = !!url && url !== this.channel?.state?.ha.url;
    const currentDashboard = this.channel?.state?.ha.dashboard ?? 'Default';
    const saveDashboard = !!dashboard && (!!engine || (dashboard !== currentDashboard && dashboard !== 'Custom'));
    if (urlChanged) {
      const error = serverError(url);
      if (error) { this.d.show({ ...s, error }); return; }
      this.d.show({ ...s, busy: true, error: undefined });
      const failed = (error: string) => {
        if (!stale()) this.d.show({
          // Saving took over from a sign-in that was still waiting: Sign in is there again.
          ...s, ha: this.channel?.state?.ha ?? s.ha, signingIn: false, note: undefined, busy: false, error,
        });
      };
      try { await this.setAddress(url, wanted); } catch (e) { failed((e as Error).message); return; }
      if (stale()) return;
      // A new address starts on the default dashboard. Another one was picked since, somewhere else.
      const picked = this.channel?.state?.ha.dashboard ?? DEFAULT_DASHBOARD;
      if (saveDashboard && ![DEFAULT_DASHBOARD, dashboard].includes(picked)) { failed(t('setup.changedElsewhere')); return; }
    }
    if (saveDashboard && (!urlChanged || this.channel?.state?.ha.dashboards?.includes(dashboard))) {
      const cur = this.d.phase();
      if (cur.phase === 'ha') this.d.show({ ...cur, busy: true, error: undefined });
      try {
        const home = homeOrigin(this.channel?.state?.ha.url);
        await this.save({
          write: c => c.setDashboard(dashboard, engine),
          applied: s => homeOrigin(s.ha.url) === home && s.ha.dashboard === dashboard && (!engine || s.ha.engine === engine),
          value: s => JSON.stringify([homeOrigin(s.ha.url), s.ha.dashboard, s.ha.engine]),
          wanted,
          answers: true,
        });
      } catch (e) {
        const now = this.d.phase();
        if (!stale() && now.phase === 'ha') this.d.show({ ...now, busy: false, error: (e as Error).message });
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

  /** Moves on without signing in: a valid address is saved as Continue would; anything else is left for the panel. */
  async skipHa(url: string): Promise<void> {
    if (serverError(url)) return this.shards();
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
      if (!stale()) this.d.show({ phase: 'shards', shards, busy: false, error: (e as Error).message });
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
  async applyPanes(on: readonly string[]): Promise<void> {
    const s = this.d.phase();
    if (s.phase !== 'panes') return;
    const wanted = this.begin('panes');
    const stale = () => !wanted();
    this.d.show({ ...s, busy: true, error: undefined });
    let st: SetupState;
    try {
      const enabled = (state: SetupState) => state.panes?.filter(p => p.on).map(p => p.id).sort();
      st = await this.save({
        write: c => c.setPanes(on),
        applied: state => JSON.stringify(enabled(state)) === JSON.stringify([...on].sort()),
        value: state => JSON.stringify([state.panes?.map(p => p.id).sort(), enabled(state)]),
        wanted,
        answers: true,
      });
    } catch (e) {
      if (!stale()) this.d.show({ ...s, busy: false, error: (e as Error).message });
      return;
    }
    if (stale()) return;
    this.panesDraft = undefined; // applied: the app's state says it now
    const radioCard = st.panes?.find((p) => p.id === 'radio');
    if (radioCard && !radioCard.on) { await this.d.done(); return; }
    await this.radio();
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
    this.d.show({
      phase: 'radio', radio: st.radio,
      note: st.radio.helper ? t('radio.status', { status: st.radio.status }) : t('radio.onlyOff'),
    });
  }

  async applyRadio(mode: string): Promise<void> {
    const s = this.d.phase();
    if (s.phase !== 'radio') return;
    const was = this.channel!.state!.radio;
    // the answer can come after the person has moved on (Done, another route): then it changes nothing here
    const wanted = this.begin('radio');
    const stale = () => !wanted();
    // keeping the mode still answers the panel's radio step (a fresh panel left on Off); an app that
    // doesn't say whether it's answered restarts the radio on a same-mode request, so it's left alone. A mode that
    // failed is asked for again: the panel stored it, and calls that answered.
    if (mode !== was.mode || was.answered === false || radioResult(was) === 'failed') {
      this.d.show({ ...s, busy: true, note: mode !== was.mode ? t('radio.switching') : s.note, error: undefined });
      try {
        const r = await this.save({
          write: c => c.setRadio(mode),
          applied: state => state.radio?.mode === mode && state.radio.answered !== false,
          // One that failed answered nothing: the same mode, still failing, may be asked for again.
          value: ({ radio }) => JSON.stringify([radio?.mode, radio && radioResult(radio) === 'failed' ? was.answered : radio?.answered]),
          wanted,
          read: c => this.radioAfter(c, mode, was.mode, wanted),
        });
        if (stale()) return;
        this.d.show({ ...s, radio: r.radio, busy: false, note: r.radio.status });
      } catch (e) {
        if (stale()) return;
        this.d.show({ ...s, busy: false, error: (e as Error).message });
        return;
      }
    }
    const plan = await this.followUp(this.channel!.state!, mode);
    if (stale()) return;
    if (plan) { this.d.show({ phase: 'radio-next', plan }); return; }
    await this.d.done();
  }

  /**
   * The state once the radio has said how [mode] went, as the panel waits for it. The panel stores a mode before it
   * applies it, so the mode alone doesn't say that it works: one that failed is the refusal whose reply was lost.
   */
  private async radioAfter(c: SetupChannel, mode: string, was: string, wanted: () => boolean): Promise<SetupState> {
    let st = c.state ?? await c.getState();
    const applying = () => wanted() && st.radio?.mode === mode && radioResult(st.radio) === 'applying';
    for (let i = 0; i < RADIO_FOLLOW_S && applying(); i++) {
      await new Promise(resolve => { setTimeout(resolve, 1000); });
      st = await c.getState();
    }
    if (mode !== was && st.radio?.mode === mode && radioResult(st.radio) === 'failed') throw new Refused(st.radio.status);
    return st;
  }

  private async followUp(st: SetupState, mode: string) {
    const app = mode === 'thread_router' ? await this.d.app().catch(() => undefined) : undefined;
    return radioPlan(mode, st.ip ?? this.ip ?? '<panel IP>', st.ha.url ?? '', st.radio.allowed, app ?? {});
  }
}
