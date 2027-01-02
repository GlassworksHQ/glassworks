// The frame's current session, outside React, so it outlives route changes and the picker can see
// a running install. Type-only imports: the picker reads this without loading the engine.
import type { KeptFastStart, StandardSession } from '../standard/session';
import type { AppInstall, Changed, Failure, SavedBackup, WizardState } from './state';
import { kilnText } from '../i18n/kiln';
import { reportsEnabled } from '../report/gatherService';
import { detectClientOs, englishKilnT, failureAdvice, isLoaderCopyRefused, type TruthFrame } from './truth';

export interface Entry {
  /** the frame's route base, its installer.json `route` */
  base: string;
  name: string;
  /** The frame's session: the wizard's install session (a Session), or a standard flow's after a frame's own install. */
  session: StandardSession;
  /** Optional frame metadata for truthful failure log summaries without loading the engine. */
  frame?: Partial<TruthFrame>;
  /** ?demo=… states; never in a production build */
  demo?: string;
  demoEntered?: boolean;
  /** The standard flow alone, after a frame's own install (a device frame's page), not the wizard's install session. */
  standard?: boolean;
  /** An install handed this session its device: the page shows it until it has finished, on any of its routes. */
  handed?: boolean;
}

/**
 * The last run that stopped with an error, kept when the person moves on from the Error screen (Try
 * again, another route, a new session), so its details and log can still be read. Cleared when a new
 * run starts.
 */
export interface LastFailure { name: string; when: Date; failure: Failure; log: string[]; summary?: string }

/**
 * The panel's history (WizardState.changed) for this browser tab, per frame base. A new session (Back
 * to Kiln, then the frame again) starts from it, and so does a reload (sessionStorage), so neither
 * forgets that an earlier step changed the panel. Only a run reaching Done clears it.
 *
 * With storage blocked (site data off), a reload forgets: the first session of a page load then
 * starts from `unknown`, never from "nothing changed".
 */
const history = new Map<string, Changed>();
/** Bases this page load has had a session for: from then on `history` alone knows. */
const seen = new Set<string>();
const storageKey = (base: string) => `kiln:changed:${base}`;

/** sessionStorage, if this browser lets the page write it (Chrome with site data blocked throws). */
function storage(): Storage | undefined {
  try {
    sessionStorage.setItem('kiln:probe', '1');
    sessionStorage.removeItem('kiln:probe');
    return sessionStorage;
  } catch { return undefined; }
}

function recall(base: string): Changed | undefined {
  if (history.has(base)) return history.get(base);
  if (seen.has(base)) return undefined;
  const store = storage();
  if (!store) return 'unknown';
  try {
    const v = store.getItem(storageKey(base));
    return v === 'written' || v === 'apps' ? v : undefined;
  } catch { return 'unknown'; } // writable but not readable: still can't recall

}

function remember(base: string, c: Changed | undefined) {
  if (c) history.set(base, c); else history.delete(base);
  if (c === 'unknown') return; // nothing to keep: it is what a page load without storage starts from
  try {
    if (c) sessionStorage.setItem(storageKey(base), c); else sessionStorage.removeItem(storageKey(base));
  } catch { /* no storage: this page load still has `history` */ }
}

/**
 * The backup the tab's latest run saved (WizardState.backup), per frame base, kept the same way: a
 * later session's Done (set-up entered again, a reload) still offers its download. The files stay in
 * IndexedDB; this is only which backup it was.
 */
type KeptBackup = SavedBackup & { downloaded?: boolean };
const backups = new Map<string, KeptBackup>();
const backupKey = (base: string) => `kiln:backup:${base}`;

function recallBackup(base: string): KeptBackup | undefined {
  if (backups.has(base) || seen.has(base)) return backups.get(base);
  try {
    const v = JSON.parse(sessionStorage.getItem(backupKey(base)) ?? 'null') as KeptBackup | null;
    return v && typeof v.id === 'string' && Array.isArray(v.files) && typeof v.bootWasPatched === 'boolean' ? v : undefined;
  } catch { return undefined; }
}

function rememberBackup(base: string, b: KeptBackup) {
  backups.set(base, b);
  try { sessionStorage.setItem(backupKey(base), JSON.stringify(b)); } catch { /* this page load still has `backups` */ }
}

/**
 * Bases whose set-up is under way in this tab: a new session (Back, a reload) then asks whether the first panel it
 * connects to is the one set-up was on. Which one it was isn't kept.
 */
const settingUp = new Set<string>();
const setUpKey = (base: string) => `kiln:set-up:${base}`;

function recallSetUp(base: string): boolean {
  if (settingUp.has(base)) return true;
  if (seen.has(base)) return false;
  try { return sessionStorage.getItem(setUpKey(base)) === '1'; } catch { return false; }
}

function rememberSetUp(base: string, underWay: boolean) {
  if (underWay) settingUp.add(base); else settingUp.delete(base);
  try {
    if (underWay) sessionStorage.setItem(setUpKey(base), '1'); else sessionStorage.removeItem(setUpKey(base));
  } catch { /* this page load still has `settingUp` */ }
}

/** The newer version of the app a set-up under way kept, by base: Done names it after Back or a reload too. */
const keptNewer = new Map<string, string>();
const keptNewerKey = (base: string) => `kiln:kept-newer:${base}`;

function recallKeptNewer(base: string): string | undefined {
  if (keptNewer.has(base) || seen.has(base)) return keptNewer.get(base);
  try {
    const version = sessionStorage.getItem(keptNewerKey(base)) ?? undefined;
    if (version !== undefined) keptNewer.set(base, version);
  } catch { /* storage off: nothing kept */ }
  return keptNewer.get(base);
}

function rememberKeptNewer(base: string, version: string | undefined) {
  if (version === undefined) keptNewer.delete(base); else keptNewer.set(base, version);
  try {
    if (version === undefined) sessionStorage.removeItem(keptNewerKey(base)); else sessionStorage.setItem(keptNewerKey(base), version);
  } catch { /* this page load still has `keptNewer` */ }
}

/**
 * The app install that this tab's set-up follows, by base, as the kept version above: after a reload its page is still the
 * app's, and Done still says what the install left. `finished` from Done on, when only a reload there needs it. Any write to
 * the device ends it (forgetAppInstall), so it is never said of another install. A demo's is kept nowhere.
 */
const appInstalls = new Map<string, AppInstall>();
const appInstallKey = (base: string) => `kiln:app-install:${base}`;

function recallAppInstall(base: string): AppInstall | undefined {
  if (appInstalls.has(base) || seen.has(base)) return appInstalls.get(base);
  try {
    const kept = JSON.parse(sessionStorage.getItem(appInstallKey(base)) ?? 'null') as AppInstall | null;
    if (kept) appInstalls.set(base, kept);
  } catch { /* storage off: nothing kept */ }
  return appInstalls.get(base);
}

function rememberAppInstall(base: string, install: AppInstall | undefined) {
  if (install) appInstalls.set(base, install); else appInstalls.delete(base);
  try {
    if (install) sessionStorage.setItem(appInstallKey(base), JSON.stringify(install)); else sessionStorage.removeItem(appInstallKey(base));
  } catch { /* this page load still has `appInstalls` */ }
}

/**
 * What the latest session knew of the job that has Android prepare the app for a fast start (issue 4769), by base: after
 * Back from Done, the next session goes on with it, on the same device only. In memory only, since it holds that device's
 * serial: a reload forgets it.
 */
const fastStarts = new Map<string, KeptFastStart>();

/**
 * A frame whose session isn't this wizard's InstallFlow (a page with its own session, until issue 621 moves
 * it onto this one): what the picker and LeaveGuard need of it. It is kept beside `current`, one per
 * frame base, so it outlives route changes too, and two frames' sessions never close each other.
 */
export interface Activity {
  base: string;
  name: string;
  /** writes to the device now: leaving or reloading the page asks first */
  writing(): boolean;
  /** busy: the route back to it, for the picker; undefined when there is nothing to come back to */
  running(): string | undefined;
  subscribe(l: () => void): () => void;
}

let current: Entry | undefined;
const activities = new Map<string, Activity>();
let activityList: Activity[] = [];
let lastFailure: LastFailure | undefined;
let unwatch: (() => void) | undefined;
const listeners = new Set<() => void>();
const notify = () => { for (const l of listeners) l(); };

function keep(e: Entry, s: WizardState) {
  if (s.screen !== 'error' || !s.failure) return;
  const advice = failureAdvice(s, detectClientOs(), e.frame, englishKilnT, (x) => x, e.session.canUndo, reportsEnabled(e.session));
  const failure = isLoaderCopyRefused(s.failure) ? { ...s.failure, title: kilnText('failure.loaderCopy.title') } : s.failure;
  lastFailure = { name: e.name, when: new Date(), failure, log: s.log, summary: advice.announceBody };
}

function watch(e: Entry) {
  unwatch?.();
  let prev = e.session.store.state;
  unwatch = e.session.store.subscribe(() => {
    const s = e.session.store.state;
    if (s.changed !== prev.changed) remember(e.base, s.changed);
    // from the first start after an install, or the first step a panel is on, until Done
    const none = s.setup.phase === 'waiting' || (s.setup.phase === 'later' && !s.setup.written); // no panel yet, as far as anybody knows
    if (s.screen === 'setup' && s.setup !== prev.setup && (!none || e.session.goesOn) && !settingUp.has(e.base)) rememberSetUp(e.base, true);
    if (s.screen === 'setup' && e.session.keptNewer !== recallKeptNewer(e.base)) rememberKeptNewer(e.base, e.session.keptNewer);
    if (!e.demo && s.screen === 'setup' && e.session.appInstall !== recallAppInstall(e.base)) rememberAppInstall(e.base, e.session.appInstall);
    if (s.screen === 'done' && prev.screen !== 'done') {
      rememberSetUp(e.base, false);
      rememberKeptNewer(e.base, undefined);
      if (!e.demo) rememberAppInstall(e.base, e.session.appInstall && { ...e.session.appInstall, finished: true });
    }
    if (s.backup && (s.backup !== prev.backup || s.downloaded !== prev.downloaded)) rememberBackup(e.base, { ...s.backup, ...(s.downloaded === s.backup.id ? { downloaded: true } : {}) });
    if (prev.screen === 'error' && s.screen !== 'error') { keep(e, prev); notify(); }
    if (s.screen === 'firing' && prev.screen !== 'firing' && lastFailure) { lastFailure = undefined; notify(); }
    prev = s;
  });
}

export const registry = {
  get: (): Entry | undefined => current,
  /**
   * Makes `e` the current session (a new install, or the first visit), and closes the one it replaces. `quiet`: called
   * while a component renders (FrameWizard's snapshot, on a frame's first visit), so the other listeners (LeaveGuard,
   * the picker) hear of it right after that render instead of during it, which React refuses ("Cannot update a
   * component while rendering a different component"). `underWay`: its install ended before a reload, set-up is next.
   * `keptNewer`: the newer version of the app that install left there. Given as undefined, it left none: one kept for an
   * earlier device goes.
   */
  set(e: Entry, o: { quiet?: boolean; underWay?: boolean; keptNewer?: string } = {}): Entry {
    if (current && current.session !== e.session) {
      keep(current, current.session.store.state);
      const fast = current.session.isClosed ? undefined : current.session.keptFastStart;
      if (fast) fastStarts.set(current.base, fast); else fastStarts.delete(current.base);
      current.session.close();
      e.session.keptFastStart ??= fastStarts.get(e.base);
    }
    current = e;
    const earlier = recall(e.base);
    const saved = recallBackup(e.base);
    const underWay = o.underWay || recallSetUp(e.base);
    // before it is watched: what the session finds itself replaces it
    if ('keptNewer' in o) rememberKeptNewer(e.base, o.keptNewer);
    if (underWay) e.session.keptNewer ??= recallKeptNewer(e.base);
    if (underWay && !e.demo) e.session.appInstall ??= registry.appInstall(e.base);
    seen.add(e.base);
    watch(e); // first, so `history` keeps what the session starts from
    if (underWay) { rememberSetUp(e.base, true); e.session.goOnFromEarlier(); }
    if (earlier) e.session.store.dispatch({ type: 'changed', by: earlier });
    if (saved && !e.session.store.state.backup) {
      const { downloaded, ...backup } = saved;
      e.session.store.dispatch({ type: 'backup', backup });
      if (downloaded) e.session.store.dispatch({ type: 'downloaded', id: backup.id });
    }
    if (o.quiet) queueMicrotask(notify); else notify();
    return e;
  },
  /** The app install that set-up at `base` follows; with `done`, also the one whose Done was reached last. */
  appInstall(base: string, done = false): AppInstall | undefined {
    const install = recallAppInstall(base);
    return install?.finished && !done ? undefined : install;
  },
  /** An install ended with the app on the device, or (undefined) another way. */
  keepAppInstall: rememberAppInstall,
  /** The device is written to: whatever an earlier install left is no longer so. */
  forgetAppInstall(base: string): void { rememberAppInstall(base, undefined); },
  /** Another panel is set up from here on: nothing this tab knows of the one before goes along, its backup least of all. */
  startOver(base: string): void {
    if (current?.base === base) { unwatch?.(); unwatch = undefined; current.session.close(); }
    remember(base, undefined);
    rememberSetUp(base, false);
    rememberKeptNewer(base, undefined);
    rememberAppInstall(base, undefined);
    backups.delete(base);
    fastStarts.delete(base);
    try {
      sessionStorage.removeItem(backupKey(base));
      // the frame pages' own: which app, whose credits, set-up still to do
      for (const k of Object.keys(sessionStorage)) if (k.startsWith(`kiln:standard:${base}:`)) sessionStorage.removeItem(k);
    } catch { /* nothing kept there */ }
  },
  /** Another frame's session, by its base. */
  activity: (base: string): Activity | undefined => activities.get(base),
  /** Every other frame's session; the same array until one is kept, for useSyncExternalStore. */
  activities: (): readonly Activity[] => activityList,
  /** Keeps `a` as its frame's session, in place of an earlier one. */
  keep<A extends Activity>(a: A): A {
    activities.set(a.base, a);
    activityList = [...activities.values()];
    notify();
    return a;
  },
  lastFailure: (): LastFailure | undefined => lastFailure,
  subscribe(l: () => void) {
    listeners.add(l);
    return () => { listeners.delete(l); };
  },
  /** Tests only. */
  clear() {
    unwatch?.(); unwatch = undefined; current = undefined; lastFailure = undefined; seen.clear();
    activities.clear(); activityList = [];
    for (const base of history.keys()) remember(base, undefined);
    backups.clear(); settingUp.clear(); keptNewer.clear(); appInstalls.clear(); fastStarts.clear();
    try { for (const k of Object.keys(sessionStorage)) if (/^kiln:(changed|backup|set-up|kept-newer|app-install):/.test(k)) sessionStorage.removeItem(k); } catch { /* none */ }
  },
};

/** The stopped run as a text file: what happened plus the advice the screen gave, then the technical log. */
export function failureLog(f: LastFailure): string {
  const detail = f.summary ?? (f.failure.happened || f.failure.body);
  return [
    `Kiln, ${f.name}`,
    `Stopped ${f.when.toISOString()}: ${f.failure.title}.`,
    detail,
    ...(f.failure.raw ? [`Error: ${f.failure.raw}`] : []),
    '',
    'Technical log:',
    ...f.log,
    '',
  ].join('\n');
}
