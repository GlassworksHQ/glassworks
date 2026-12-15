'use client';
// The wizard's screens (docs/design/kiln): one idea each, a short heading, at most one line under
// it, one ember button. They read the state and call the session; none keeps hardware state.
import { Outcome } from '../components/Outcome';
import * as Collapsible from '@radix-ui/react-collapsible';
import * as Dialog from '@radix-ui/react-dialog';
import * as RadioGroup from '@radix-ui/react-radio-group';
import { paneById } from '@glassworks/frame-card';
import { fmtSize } from '@glassworks/kiln-core';
import { hostOs } from './explain';
import Link from 'next/link';
import { BuiltOn, stepCredits } from '../components/Credit';
import { SilentUpdates } from '../components/SilentUpdates';
import { StarOnGitHub } from '../components/StarOnGitHub';
import { LastRun } from '../components/LastRun';
import { useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { Recovery } from '../recovery/Recovery';
import type { AppPhase, AskCopy, AskKind, KilnFrame, UndoDepth } from '@glassworks/kiln-core';
import type { StandardFrame } from '../standard/frame';
import { describeBackup, type StandardSession } from '../standard/session';
import type { Session } from './session';
import { HomeAssistant, Panes, Radio, RadioNext, Wifi } from '../setup/steps';
import { eta, firingSteps, undoCanFactoryReset, undoCanSkipRemove, undoDepth, undoDepths, undoGivenBack, type Setup, type WizardState, type DoneState } from './state';
import x from './screens.module.css';
import { Foot, TroubleReport } from '../components/Nav';
import { BrowserAsk, DriverNote, Hands, Instructions, Note, Progress, Usually, Wait, type ProgressRow } from '../components/Kit';
import { rich } from '../device/rich';

type P = { s: WizardState; session: Session; frame: KilnFrame };
/** The standard flow's screens (every frame's steps after its install): any frame's session, the frame as the flow reads it. */
type SP = { s: WizardState; session: StandardSession; frame: StandardFrame };


/**
 * 2 · Connect: the drawing, and beside it the frame's numbered steps to tick off (its `recoverySteps`), so both fit the
 * first screen. The picker opens inside the click.
 */
export function Connect({ s, session, frame }: P) {
  const os = useMemo(() => hostOs(), []);
  const driver = os === 'other' ? undefined : frame.drivers[os];
  const steps = frame.recoverySteps;
  const pads = !!frame.recovery.button?.bridge;
  const uart = frame.recovery.uart;
  const note = frame.recoveryNote;
  const undo = s.flow === 'undo';
  const depth = undo ? undoDepth(s.undo, frame) : undefined;
  const wipes = depth === 'factory' && !!frame.wayBack?.wipe;
  const the = frame.the ?? `the ${frame.short}`;
  return (
    <section className="card" aria-labelledby="h">
      <h2 id="h">Put the panel in recovery mode</h2>
      <p className="lede">{undo
        ? (wipes
          ? 'Once it connects, Kiln will restore your backup and erase the panel.'
          : 'Once it connects, Kiln will restore your original software from your backup.')
        : frame.recipe.fel.checkpoint ? 'Kiln saves and verifies the loader first. It saves the full backup later, before replacing the boot image.'
        : `Nothing changes on ${frame.the} yet. Kiln backs up your original software first, before writing anything.`}</p>
      {undo && s.undo.appsBack && <Note tone="ok" title={frame.undo.giveBack.back} />}
      {undo && s.undo.appsBack && s.undo.inRecovery && (
        <Note tone="info" title={`${the.charAt(0).toUpperCase()}${the.slice(1)} is restarting into recovery mode by itself`}>
          No need to open it this time. Click Connect and pick <code>{frame.felPick}</code>. If it isn’t listed after a minute, use the steps below.
        </Note>
      )}
      {undo && !s.undo.appsBack && s.undo.tried && (
        <Note tone="info" title={s.undo.skipped ? `Skipped removing ${frame.app}` : `Couldn’t remove ${frame.app} first`}>
          {wipes
            ? `The factory reset will remove ${frame.app} after your backup is restored.`
            : `Kiln will restore the original boot software without touching app data. If ${frame.app} was already installed, it will remain on ${the}.`}
        </Note>
      )}
      {/* how long the whole install takes, from the frame's words, in the same line as a choice card's */}
      {!undo && <Usually time={frame.time?.total} />}
      {note && (
        <Note tone="info" title={note.title}>
          {note.body}
          {note.link && <>{' '}<a className="link" href={note.link.href} target="_blank" rel="noopener">{note.link.text}</a></>}
        </Note>
      )}
      <DriverNote os={os} line={driver} guide={frame.help.drivers} />
      {steps?.length
        ? <div className="howto">
            <div className="howto-art"><Recovery data={frame.recovery} /></div>
            <Instructions steps={steps.map((x) => rich(x))} label="Recovery mode, by hand" />
          </div>
        : <Recovery data={frame.recovery} />}
      {!undo && s.changed && <Note tone="info">{s.changed === 'unknown' ? 'Kiln can’t tell whether an earlier attempt in this tab changed the panel.' : 'An earlier attempt already changed the panel.'}</Note>}
      <BrowserAsk listed={frame.felPick} short={frame.short} the={frame.the ?? `the ${frame.short}`}>
        It shows a list of devices. Pick <code>{frame.felPick}</code>, which is your panel in recovery mode, then click Connect.
      </BrowserAsk>
      <LastRun />
      <BuiltOn credits={stepCredits(frame.id, frame.credits, undo ? ['boot'] : undefined)} />
      <Foot back={undo && s.undo.appsBack ? { run: () => void session.click('undo', () => session.openUndo()) } : undefined} busy={!!s.busy}>
        <span className="links">
          <Dialog.Root>
            <Dialog.Trigger className="btn ghost">Show me a photo</Dialog.Trigger>
            <Dialog.Portal>
              <Dialog.Overlay className="overlay" />
              <Dialog.Content className="sheet" style={{ width: 'min(640px, calc(100vw - 32px))' }}>
                <Dialog.Title asChild><h3>{uart ? `The ${uart.label} header` : pads ? 'The recovery pads' : 'The recovery button'}</h3></Dialog.Title>
                <img className="photo" src={frame.photo.src} width={frame.photo.width} height={frame.photo.height} alt={frame.photoAlt} />
                <Dialog.Description>{uart
                  ? uart.what
                  : pads
                    ? 'The photo shows the pads on the circuit board.'
                    : `Look for ${frame.recovery.button?.what}${frame.recovery.cover ? ', rather than the reset button on the outside of the case' : ''}.`}</Dialog.Description>
                <Dialog.Close className="btn ghost">Close</Dialog.Close>
              </Dialog.Content>
            </Dialog.Portal>
          </Dialog.Root>
          {/* an earlier attempt changed the panel (a reload mid-write): going back is as near as installing again */}
          {!undo && s.changed && s.changed !== 'unknown' && <button type="button" className="btn ghost" disabled={!!s.busy} onClick={() => void session.click('undo', () => session.openUndo())}>Undo with your backup</button>}
        </span>
        <button type="button" className="btn ember" disabled={!!s.busy} onClick={() => void session.click('connect', () => session.connectFel())}>Connect</button>
      </Foot>
    </section>
  );
}

/** 3 · Your turn: a sheet over the step when the browser needs a click. */
export function YourTurn({ s, session, asks, the = 'the panel' }: { s: WizardState; session: StandardSession; asks: Partial<Record<AskKind, AskCopy>>; the?: string }) {
  const ask = s.ask;
  const copy = ask && asks[ask.kind];
  return (
    <Dialog.Root open={!!ask}>
      <Dialog.Portal>
        <Dialog.Overlay className="overlay" />
        <Dialog.Content className="sheet confirmation" onEscapeKeyDown={(e) => e.preventDefault()} onPointerDownOutside={(e) => e.preventDefault()}>
          {copy && <>
            <span className="label"><span className="pulse" />Your turn</span>
            <Dialog.Title asChild><h3>{copy.title}</h3></Dialog.Title>
            <Dialog.Description>{copy.body} When the USB mode changes, your browser asks you to confirm the device again.</Dialog.Description>
            <div className="confirm-pick"><span>Choose this device</span><code>{copy.pick}</code></div>
            <button type="button" className="btn ember pulsing" disabled={ask.busy} onClick={() => void session.asks.click()}>{`Choose ${the}`}</button>
            {ask.busy && <p className="status work" role="status">{`Select ${the} in the browser list…`}</p>}
            {ask.error && <p className="status err" role="alert">{ask.error}</p>}
            {/* set-up's connect only: after a reload with the device off, the person isn't stuck in the sheet */}
            {ask.kind === 'connect' && !ask.busy && session.asks.declinable() && <button type="button" className="link" onClick={() => session.asks.decline()}>Not now</button>}
          </>}
        </Dialog.Content>
      </Dialog.Portal>
    </Dialog.Root>
  );
}

function TechLog({ s }: { s: WizardState }) {
  const [open, setOpen] = useState(false);
  return (
    <Collapsible.Root open={open} onOpenChange={setOpen} className="tech">
      <Collapsible.Trigger className="link">{open ? 'Hide technical log' : 'Technical log'}</Collapsible.Trigger>
      <Collapsible.Content className="tech">
        {s.parts.length > 0 && (
          <div className="parts">
            {s.parts.map(([p, x]) => (
              <span key={p} style={{ display: 'contents' }}>
                <code>{p}</code>
                <span className="small">{x.size ? fmtSize(x.size) : ''}</span>
                <span className="h">{x.sha256 ?? (x.state === 'cur' && x.pct !== undefined ? `${Math.round(x.pct * 100)}%` : x.state === 'pend' ? '–' : '')}</span>
              </span>
            ))}
          </div>
        )}
        <pre className="rawlog">{[...s.log].reverse().join('\n') || 'Nothing yet.'}</pre>
      </Collapsible.Content>
    </Collapsible.Root>
  );
}

/** 4 · Install: the firing. Every step with its mark and its word, what the person does (nothing), the log on request. */
export function Firing({ s, session, frame }: P) {
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => { const t = setInterval(() => setNow(Date.now()), 1000); return () => clearInterval(t); }, []);
  const writesLoader = !!frame.recipe.fel.writes;
  const steps = firingSteps(s, frame.short, writesLoader);
  const at = steps.findIndex((m) => !m.done);
  const undo = s.flow === 'undo';
  // how long a step usually takes, where the frame's words say: the restart is the install's first boot
  const time = (m: (typeof steps)[number]) => (!undo && m.step ? frame.time?.steps?.[m.step] : undefined);
  const rows: ProgressRow[] = steps.map((m, i) => ({ id: m.text, label: m.text, state: m.done ? 'done' : i === at ? (s.ask ? 'turn' : 'now') : 'next', ...(time(m) ? { time: time(m) } : {}) }));
  return (
    <section className="card" aria-labelledby="h">
      <h2 id="h">{undo ? 'Restoring original software' : 'Installing Glassworks'}</h2>
      {!s.ask && <Hands the={frame.the ?? `the ${frame.short}`} />}
      <Progress rows={rows} label={s.progress.title} overall={s.progress.overall} aside={s.ask ? undefined : eta(s, now)} />
      {/* what keeps the person safe while it writes (issue 672): the backup comes first, and every write is read back */}
      <Note tone={!undo && (s.progress.phase === 'boot' || s.progress.phase === 'backup') ? 'info' : 'ok'}>{undo ? 'Kiln verifies every part after writing it.'
        : frame.recipe.fel.checkpoint && (s.progress.phase === 'boot' || s.progress.phase === 'backup') ? 'Kiln verifies the loader backup first. The full Undo backup is still pending.'
        : s.progress.phase === 'boot' || s.progress.phase === 'backup' ? `Kiln backs up the ${frame.short} before it writes anything.`
        : 'Your backup is saved in this browser. Kiln reads every write back to check it.'}</Note>
      {!undo && s.backupSavedThisRun && s.backup && (
        <div className={x.step} role="group" aria-label="Saved backup">
          <BackupDownload backup={describeBackup(s.backup)} session={session} stopped />
        </div>
      )}
      <BuiltOn credits={stepCredits(frame.id, frame.credits, undo ? ['boot'] : undefined)} />
      <TechLog s={s} />
    </section>
  );
}

const zones = () => (Intl as { supportedValuesOf?: (k: string) => string[] }).supportedValuesOf?.('timeZone') ?? [];
const LOCALES = ['en-US', 'en-GB', 'en-AU', 'en-CA', 'de-DE', 'fr-FR', 'fr-CA', 'es-ES', 'es-US', 'es-MX', 'it-IT', 'nl-NL', 'pt-PT', 'pt-BR',
  'pl-PL', 'cs-CZ', 'sv-SE', 'da-DK', 'nb-NO', 'fi-FI', 'ru-RU', 'uk-UA', 'tr-TR', 'el-GR', 'hu-HU', 'ro-RO', 'ja-JP', 'ko-KR', 'zh-CN', 'zh-TW', 'zh-HK'];

/**
 * The app going in, as the panel reports it (provision's AppPhase): one row per APK the recipe
 * installs, with its copy and its `pm install`, and the steps between. Android stops and restarts
 * Glassworks while it installs and optimises it, and again on its first start: say so, so a restarting
 * panel reads as progress.
 */
type Row = 'kiosk' | 'home' | 'keyboard' | 'prefs' | 'start';
const ROWS: { id: Row; text: (app: string) => string }[] = [
  { id: 'kiosk', text: (app) => `Install ${app}` },
  { id: 'home', text: () => 'Set it as the home screen' },
  { id: 'keyboard', text: () => 'Install the on-screen keyboard' },
  { id: 'prefs', text: () => 'Apply your language, time zone, and clock' },
  { id: 'start', text: () => 'Start Glassworks' },
];
const rowOf = (p: AppPhase): Row => (p.step === 'apk' ? (p.apk as Row) : p.step);

/**
 * `update`: the app was on the panel already. Then `pm install -r` stops it while it runs, it comes
 * back, and the end of dex2oat restarts it again (web-installer.md §7.1 in the frame's research). A first
 * install has no app running, so nothing there is said to restart.
 */
function nowSays(p: AppPhase, update: boolean): { sub?: string; note?: string } {
  if (p.step === 'apk' && p.stage === 'copy') return { sub: `Copying the app to the panel${p.pct === undefined ? '' : ` · ${p.pct}%`}` };
  if (p.step === 'apk' && p.apk === 'kiosk') {
    return { sub: 'Android is installing and optimizing it for this panel', note: update ? 'The app restarts briefly while it updates — that\'s normal.' : undefined };
  }
  if (p.step === 'apk') return { sub: 'Android is installing it' };
  return {};
}

function Installing({ frame, setup }: { frame: Pick<StandardFrame, 'app'>; setup: Extract<Setup, { phase: 'settings' }> }) {
  const seen = setup.installing ?? [];
  const now = seen.at(-1);
  const reached = new Set(seen.map(rowOf));
  const cur = now ? ROWS.findIndex((r) => r.id === rowOf(now)) : 0;
  // the keyboard row while it is still to come, if asked for; one passed without an install is left out. Applying the
  // settings to an app already on (`apply`) has only their row.
  const rows = setup.apply ? ROWS.filter((r) => r.id === 'prefs')
    : ROWS.filter((r, i) => r.id !== 'keyboard' || reached.has('keyboard') || (setup.chosen?.keyboard !== false && i > cur));
  const at = rows.findIndex((r) => r.id === ROWS[cur]?.id);
  const { sub, note } = now ? nowSays(now, setup.update) : {};
  // the list changes only its marks, which a live region doesn't read: say the step in words
  const says = [rows[at]?.text(frame.app), sub, note].filter(Boolean).join('. ').replace(/\.\./g, '.');
  return (
    <section className="card" aria-labelledby="h">
      <h2 id="h">{setup.apply ? 'Language and time' : setup.update ? `Updating ${frame.app}` : `Installing ${frame.app}`}</h2>
      <Hands the="the panel">Keep the panel plugged in while this finishes. It usually takes about a minute.</Hands>
      <Progress live={false} label={setup.apply ? 'Language and time' : `Installing ${frame.app}`}
        rows={rows.map((r, i): ProgressRow => ({ id: r.id, label: r.text(frame.app), state: i < at ? 'done' : i === at ? 'now' : 'next', ...(i === at && sub ? { note: sub } : {}) }))} />
      {note && <p className="small" aria-hidden="true">{note}</p>}
      <p className="visually-hidden" role="status">{says}</p>
    </section>
  );
}

/**
 * Language, time zone and clock, defaulting to this computer's; then the app goes in, or (`apply`, an app the install
 * put on) they go to it. The on-screen keyboard only on a frame with touch, and only where the step installs.
 */
function Settings({ s, session, frame, setup }: SP & { setup: Extract<Setup, { phase: 'settings' }> }) {
  const here = typeof navigator === 'undefined' ? 'en-US' : navigator.language || 'en-US';
  const locales = useMemo(() => {
    const tags = [...LOCALES];
    if (/^[a-z]{2,3}-[A-Z]{2}$/.test(here) && !tags.includes(here)) tags.push(here);
    const names = new Intl.DisplayNames([here], { type: 'language' });
    return tags.map((t) => ({ t, n: names.of(t) ?? t })).sort((a, b) => a.n.localeCompare(b.n, here));
  }, [here]);
  const tzHere = Intl.DateTimeFormat().resolvedOptions().timeZone;
  const tzs = useMemo(zones, []);
  const was = setup.chosen;
  const [locale, setLocale] = useState(() => was ? was.locale ?? '' : (LOCALES.includes(here) ? here : LOCALES.find((t) => t.split('-')[0] === here.split('-')[0]) ?? ''));
  const [tz, setTz] = useState(was ? was.timezone ?? '' : tzs.includes(tzHere) ? tzHere : '');
  const [clock, setClock] = useState(was ? (was.clock24 ? '24' : '12') : new Intl.DateTimeFormat(here, { hour: 'numeric' }).resolvedOptions().hour12 ? '12' : '24');
  const offersKeyboard = frame.touch && frame.offersKeyboard !== false;
  const [keyboard, setKeyboard] = useState(offersKeyboard && (was?.keyboard ?? true));
  const busy = !!setup.installing;
  // kept as it changes, so going to another set-up step and back doesn't lose an edit not yet installed
  useEffect(() => {
    session.keepSettings({ locale: locale || undefined, timezone: tz || undefined, clock24: clock === '24', keyboard });
  }, [session, locale, tz, clock, keyboard]);
  if (setup.installing) return <Installing frame={frame} setup={setup} />;
  return (
    <section className="card" aria-labelledby="h">
      <h2 id="h">{setup.update && !setup.apply ? `Update ${frame.app}` : 'Language and time'}</h2>
      <p className="lede">{setup.update && !setup.apply
        ? 'Your panel\'s Wi-Fi and Home Assistant setup stay intact. Review language and time below (or choose “Leave as it is”), then install the update.'
        : 'These start from your computer\'s settings, and you can change them anytime later.'}</p>
      <div className="fields">
        <label className="field"><span>Language</span>
          <select className="select" value={locale} onChange={(e) => setLocale(e.target.value)} disabled={busy}>
            <option value="">Leave as it is</option>
            {locales.map(({ t, n }) => <option key={t} value={t}>{n} ({t})</option>)}
          </select>
        </label>
        <label className="field"><span>Time zone</span>
          <select className="select" value={tz} onChange={(e) => setTz(e.target.value)} disabled={busy}>
            <option value="">Leave as it is</option>
            {tzs.map((z) => <option key={z} value={z}>{z.replace(/_/g, ' ')}</option>)}
          </select>
        </label>
      </div>
      <div className="spread">
        <RadioGroup.Root className="seg" value={clock} onValueChange={setClock} aria-label="Clock" disabled={busy}>
          <RadioGroup.Item value="12">12-hour</RadioGroup.Item>
          <RadioGroup.Item value="24">24-hour</RadioGroup.Item>
        </RadioGroup.Root>
        {offersKeyboard && !setup.apply && <label className="check"><input type="checkbox" checked={keyboard} onChange={(e) => setKeyboard(e.target.checked)} disabled={busy} /> On-screen keyboard</label>}
      </div>
      {setup.error && <p className="status err" role="alert">{setup.error}</p>}
      <Foot>
        {setup.apply ? <span /> : <span className="small">Takes about a minute.</span>}
        <button type="button" className="btn ember" disabled={busy || !!s.busy}
          onClick={() => void session.click('install-app', () => session.installApp({ locale: locale || undefined, timezone: tz || undefined, clock24: clock === '24', keyboard }))}>
          {setup.apply ? 'Continue' : setup.update ? 'Update and continue' : `Install ${frame.app}`}
        </button>
      </Foot>
    </section>
  );
}

export function Waiting({ setup }: { setup: Extract<Setup, { phase: 'waiting' }> }) {
  const connecting = /^Connecting\b/.test(setup.note);
  return (
    <section className="card" aria-labelledby="h">
      <h2 id="h">{connecting ? 'Connecting to the panel' : 'Starting the panel'}</h2>
      <Wait what={setup.note} typical={setup.typical} note="Nothing to do. Kiln goes on by itself when it’s ready." />
    </section>
  );
}

/** A pane's icon from the pane catalog (packages/frame-card: each pane's icon.svg). */
const paneIcon = (id: string) => paneById(id)?.icon;

/** The set-up step, one phase at a time. */
export function SetUp(p: SP) {
  const setup = p.s.setup;
  switch (setup.phase) {
    case 'waiting': return <Waiting setup={setup} />;
    case 'settings': return <Settings {...p} setup={setup} />;
    case 'wifi': return <Wifi busy={!!p.s.busy} steps={p.session} setup={setup} />;
    case 'ha': return <HomeAssistant key="ha" busy={!!p.s.busy} steps={p.session} setup={setup} />;
    case 'panes': return <Panes busy={!!p.s.busy} steps={p.session} setup={setup} icons={paneIcon} />;
    case 'radio': return <Radio key={setup.radio.mode} busy={!!p.s.busy} steps={p.session} setup={setup} />;
    case 'radio-next': return <RadioNext busy={!!p.s.busy} steps={p.session} setup={setup} />;
  }
}

/**
 * On Done: the device's Manage page (`http://<address>:8099/`, the app's own page once it is set up), where set-up's
 * choices can change later. It asks for a code the device shows. `the`: how a sentence names the device (a DeviceFrame `the`).
 */
export function ManagePageRow({ href, the }: { href: string; the: string }) {
  return (
    <div className="well">
      <span className="grow"><span>{`You can change any of these later on the Manage page, using a 6-digit code shown on ${the}.`}</span><span className="small"><code>{href}</code></span></span>
      <a className="btn ghost" href={href} target="_blank" rel="noopener">Open</a>
    </div>
  );
}

function BackupDownload({ backup, session, stopped = false }: {
  backup: NonNullable<DoneState['backup']>;
  session: StandardSession;
  stopped?: boolean;
}) {
  const [preparing, setPreparing] = useState(false);
  const [preview, setPreview] = useState(false);
  const [error, setError] = useState(false);
  async function saveBackup() {
    if (session.simulated) {
      setPreview(true);
      return;
    }
    setError(false);
    setPreparing(true);
    try { await session.downloadBackup(); }
    catch { setError(true); }
    finally { setPreparing(false); }
  }
  return (
    <>
      <div className={x.archive}>
        <svg aria-hidden="true" width="42" height="50" viewBox="0 0 42 50" fill="none" stroke="currentColor" strokeWidth="1.6" strokeLinejoin="round">
          <path d="M6 2h19l12 12v29a5 5 0 0 1-5 5H6a4 4 0 0 1-4-4V6a4 4 0 0 1 4-4Z" fill="var(--well)" />
          <path d="M25 2v12h12M13 3v19m-3-16h3m0 4h3m-6 4h3m0 4h3" />
          <rect x="10" y="22" width="6" height="9" rx="2" />
        </svg>
        <div className={x.file}>
          <strong>{backup.name}</strong>
          <span id="backup-info">{backup.info}</span>
        </div>
        <button type="button" className={stopped || backup.diagnostic ? 'btn ghost' : 'btn ember'} disabled={preparing} aria-describedby="backup-info" onClick={() => { void saveBackup(); }}>
          <svg width="17" height="17" viewBox="0 0 24 24" aria-hidden="true" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round">
            <path d="M12 3v12m-5-5 5 5 5-5M4 16v4h16v-4" />
          </svg>
          {preparing ? 'Preparing…' : backup.diagnostic ? 'Download diagnostic ZIP' : stopped ? 'Download backup' : 'Download ZIP'}
        </button>
      </div>
      <p className="small">{backup.hint}{!stopped && !backup.diagnostic && <> To restore this panel, select <b>Undo</b> and then <b>Choose a backup file</b>.</>}</p>
      {error && <p role="alert" className="status err">{backup.diagnostic ? 'Kiln couldn’t download the diagnostic ZIP. Try again before leaving this screen.' : 'Kiln couldn’t download this backup. Try again or use a saved ZIP in Undo.'}</p>}
      {preview && <p role="status" className="small">This demo has no device data. After a real install, this button downloads your backup ZIP.</p>}
      {backup.error && <p className="status err" role="alert">{backup.error}</p>}
    </>
  );
}

/**
 * 7 · Done: in one line. The backup is one row whose download is the ember action; undo is a link. `children`: what a
 * frame's own install left to say (a device frame's page), under the standard flow's lines.
 */
export function Done({ s, session, frame, children }: SP & { children?: ReactNode }) {
  const d = s.done!;
  return (
    <section className="card" aria-labelledby="h">
      <Outcome>{d.title}</Outcome>
      {/* with a backup, two steps in order (issue 672): keep the backup first, then Home Assistant */}
      {d.backup ? <>
        <div className={x.step} role="group" aria-labelledby="backup-h">
          <h3 id="backup-h">First, save your backup</h3>
          <BackupDownload backup={d.backup} session={session} />
        </div>
        <div className={x.step} role="group" aria-labelledby="next-h">
          <h3 id="next-h">Then, in Home Assistant</h3>
          <p className="lede">{d.body}</p>
        </div>
      </> : <p className="lede">{d.body}</p>}
      {d.updates && <SilentUpdates words={d.updates} />}
      {children}
      {d.managePage && <ManagePageRow href={d.managePage} the={`the ${frame.short}`} />}
      {s.flow === 'install' && <BuiltOn credits={stepCredits(frame.id, frame.credits)} />}
      {s.flow === 'install' && <StarOnGitHub />}
      <Foot back={null}>
        {s.flow === 'install' && session.canUndo ? <button type="button" className="btn ghost" onClick={() => void session.undo()}>Undo</button> : <span />}
        <Link className={`btn ${d.backup ? 'ghost' : 'ember'}`} href="/">Back to Kiln</Link>
      </Foot>
    </section>
  );
}

/**
 * 8a · Undo step 1 (Backup): choose how to restore and confirm which backup to use. Nothing touches the panel yet;
 * Continue checks the backup and moves to Remove Glassworks (or straight to Recovery if that step is already done).
 */
export function Undo({ s, session, frame }: P) {
  const u = s.undo;
  const file = useRef<HTMLInputElement>(null);
  const depths = undoDepths(frame);
  const depth = undoDepth(u, frame);
  const the = frame.the ?? `the ${frame.short}`;
  const refused = u.note?.kind === 'err' && !u.note.usable;
  return (
    <section className="card" aria-labelledby="h">
      <h2 id="h">Restore original software</h2>
      <p className="lede">{depths.length > 1
        ? `Choose how to restore ${the} and which backup to use. Nothing changes on ${the} yet.`
        : `${frame.undo[depth].detail} Nothing changes on ${the} yet.`}</p>
      {depths.length > 1 && (
        <RadioGroup.Root className="list" value={depth} onValueChange={(v) => session.store.dispatch({ type: 'undo', patch: { depth: v as UndoDepth } })} aria-label="Restore option">
          {depths.map((d) => (
            <RadioGroup.Item key={d} value={d} className="opt"><span className="rd" /><span className="t"><span>{frame.undo[d].title}</span><small>{frame.undo[d].detail}</small></span></RadioGroup.Item>
          ))}
        </RadioGroup.Root>
      )}
      {u.source === 'browser' && u.inBrowser ? (
        <div className="well">
          <span className="grow"><span>{u.locked ? 'Backup for this restore' : 'Backup saved in this browser'}</span><span className="small">{u.inBrowser}</span></span>
          <button type="button" className="btn ghost" onClick={() => session.downloadUndoBackup()}>Download backup</button>
        </div>
      ) : u.source === 'file' && u.ready && u.file ? (
        <div className="well">
          <span className="grow"><span>{u.locked ? 'Backup for this restore' : 'Backup file'}</span><span className="small">{u.file}</span></span>
        </div>
      ) : u.checking ? (
        <Note tone="info" title="Checking backup file">{u.file}</Note>
      ) : u.source === 'file' && u.file ? (
        <Note tone="bad" title="Couldn’t open that backup file">{u.file}</Note>
      ) : !u.note ? (
        <Note tone="info" title="No backup saved in this browser">Choose a backup .zip file from your computer to continue.</Note>
      ) : null}
      {u.note && (
        <Note tone={refused ? 'bad' : u.note.kind === 'ok' ? 'ok' : 'info'} title={u.note.title}>
          {u.note.sub}
          {u.note.link && <>{' '}<a className="link" href={u.note.link.href} target="_blank" rel="noopener">{u.note.link.text}</a></>}
        </Note>
      )}
      <input ref={file} type="file" accept=".zip" hidden onChange={(e) => { const f = e.target.files?.[0]; if (f) void session.undoFromFile(f); }} />
      <Foot back={{ href: '/' }} busy={!!s.busy}>
        {/* the panel was changed against this backup: no other may be picked now */}
        {u.locked ? <span /> : <span className="links">
          {u.source === 'file' && u.inBrowser && <button type="button" className="btn ghost" disabled={u.checking || !!s.busy} onClick={() => void session.undoFromBrowser()}>Use browser backup</button>}
          <button type="button" className="btn ghost" disabled={u.checking || !!s.busy} onClick={() => file.current?.click()}>{u.source === 'file' ? 'Choose another file' : 'Choose a backup file'}</button>
        </span>}
        <button type="button" className="btn ember" disabled={!u.ready || u.checking || !!s.busy || refused} onClick={() => void session.click('undo-continue', () => session.undoContinue())}>
          Continue
        </button>
      </Foot>
      <p className="small">Prefer the command line? <code>{frame.help.undoCli}</code></p>
    </section>
  );
}

/**
 * 8b · Undo step 2 (Remove Glassworks): connect to the running panel over adb to remove Glassworks and turn the
 * maker's apps back on, before recovery mode. The browser's adb picker opens synchronously inside the click handler.
 */
export function UndoRemove({ s, session, frame }: P) {
  const u = s.undo;
  const depth = undoDepth(u, frame);
  const words = frame.undo.giveBack;
  const the = frame.the ?? `the ${frame.short}`;
  const wipes = depth === 'factory' && !!frame.wayBack?.wipe;
  const canSkip = undoCanSkipRemove(u, frame);
  const canFactory = undoCanFactoryReset(frame);
  const giving = u.note?.kind === 'busy';
  const canGoOn = undoGivenBack(u, frame);
  const stopped = !giving && !canGoOn && u.note?.kind === 'err';
  if (giving) {
    return (
      <section className="card" aria-labelledby="h">
        <h2 id="h">{words.giving}</h2>
        <Wait what={u.note?.sub || words.giving} note={`Keep ${the} plugged in and this tab open.`} />
      </section>
    );
  }
  return (
    <section className="card" aria-labelledby="h">
      <h2 id="h">{`Remove ${frame.app}`}</h2>
      <p className="lede">{canGoOn
        ? 'You can try again, or go on to recovery mode without this step.'
        : words.lede}</p>
      {u.note && (
        <Note tone={canGoOn ? 'turn' : u.note.kind === 'err' ? 'bad' : 'info'} title={u.note.title}>
          {u.note.sub}
          {u.note.link && <>{' '}<a className="link" href={u.note.link.href} target="_blank" rel="noopener">{u.note.link.text}</a></>}
        </Note>
      )}
      {!canGoOn && !(stopped && u.tried) && (
        <BrowserAsk listed={frame.asks.connect.pick} short={frame.short} the={the}>
          It shows a list of devices. Pick <code>{frame.asks.connect.pick}</code>, which is {the}, then click Connect.
        </BrowserAsk>
      )}
      {!canGoOn && canSkip && (
        <p className="small">{wipes
          ? `If ${the} won’t start or isn’t listed, you can skip this step. The factory reset will remove ${frame.app} anyway.`
          : `If ${the} won’t start Android, you can restore the boot image alone without removing ${frame.app}. App data is left as it is, so ${frame.app} stays installed if it was already set up.`}</p>
      )}
      <Foot busy={!!s.busy}>
        {canGoOn ? (
          <>
            <button type="button" className="btn ghost" disabled={!!s.busy} onClick={() => void session.click('undo-remove', () => session.undoRemove())}>Try again</button>
            <button type="button" className="btn ember" disabled={!!s.busy} onClick={() => void session.click('undo-continue', () => session.undoContinue())}>Continue to recovery mode</button>
          </>
        ) : stopped && u.tried && canFactory ? (
          <>
            <button type="button" className="btn ghost" disabled={!!s.busy} onClick={() => void session.click('undo-factory', () => session.undoSwitchToFactory())}>Switch to factory reset</button>
            <button type="button" className="btn ember" disabled={!!s.busy} onClick={() => void session.click('undo-remove', () => session.undoRemove())}>Try again</button>
          </>
        ) : (
          <>
            {canSkip
              ? <button type="button" className="btn ghost" disabled={!!s.busy} onClick={() => void session.click('undo-skip', () => session.undoSkipRemove())}>{wipes ? 'Panel won’t start? Skip' : stopped && u.tried ? 'Restore boot only' : 'Panel won’t start? Restore boot only'}</button>
              : <span />}
            <button type="button" className="btn ember" disabled={!!s.busy} onClick={() => void session.click('undo-remove', () => session.undoRemove())}>
              {stopped ? 'Try again' : `Remove ${frame.app}`}
            </button>
          </>
        )}
      </Foot>
    </section>
  );
}

/** 9 · When something fails: what happened, whether anything was written, the most likely fix. */
/** `help`: the frame's help links (the wizard's install frames have them). */
export function Failure({ s, session, help }: { s: WizardState; session: StandardSession; help?: KilnFrame['help'] }) {
  const f = s.failure!;
  const [open, setOpen] = useState(false);
  const retry = () => {
    if (s.flow === 'install' && f.at >= 3) void session.click('resume', () => session.route('resume'));
    else session.retryConnection();
  };
  return (
    <section className="card err" aria-labelledby="h" role="alert">
      <Outcome stopped>{f.title}</Outcome>
      {f.happened && f.fix ? <>
        {/* whether the device is safe, always first (docs/design/kiln/system.md, errors) */}
        <Note tone={f.wrote ? 'info' : 'ok'} role="status">{f.happened}</Note>
        <div className="fix" role="group" aria-labelledby="fix-h">
          <b id="fix-h">How to fix it</b>
          <span>{f.fix}</span>
        </div>
      </> : <p className="lede">{f.body}</p>}
      {f.backup && (
        <div className={x.step} role="group" aria-label="Saved backup">
          <BackupDownload backup={f.backup} session={session} stopped />
        </div>
      )}
      <Collapsible.Root open={open} onOpenChange={setOpen} className="tech">
        <Foot back={null}>
          <span className={x.helpActions}>
            <Collapsible.Trigger className="link">{open ? 'Hide help' : 'More help'}</Collapsible.Trigger>
            <TroubleReport />
          </span>
          <span className={x.recoveryActions}>
            {f.wrote && <button type="button" className="btn ghost" onClick={retry}>Try again</button>}
            {f.wrote
              ? <button type="button" className="btn ember" onClick={() => void session.undo()}>Undo with your backup</button>
              : <button type="button" className="btn ember" onClick={retry}>Try again</button>}
          </span>
        </Foot>
        <Collapsible.Content className="more">
          <ol className="tips">{f.tips.map(([b, t]) => <li key={b}><b>{b}</b> {t}</li>)}</ol>
          {f.raw && <pre className="raw">{f.raw}</pre>}
          {help && !f.wrote && session.canUndo && (
            <button type="button" className="link" onClick={() => void session.undo()}>Undo with your backup</button>
          )}
          {help && <p className="small">Prefer the command line? <code>{help.undoCli}</code> (<a className="link" href={help.undo} target="_blank" rel="noopener">restore guide</a>)</p>}
          <TechLog s={s} />
        </Collapsible.Content>
      </Collapsible.Root>
    </section>
  );
}

/** The browser check, as a screen only when it fails. */
/** `children`: what else the frame offers without USB (a download from the device's own browser), as the card's foot. */
export function Browser({ children }: { children?: ReactNode } = {}) {
  const secure = typeof window !== 'undefined' && isSecureContext;
  return (
    <section className="card err" aria-labelledby="h">
      <h2 id="h">{secure ? 'Use Chrome or Edge' : 'Open this page over HTTPS'}</h2>
      <p className="lede">{secure
        ? 'This browser can’t talk to USB devices. Open Kiln in Chrome or Edge on a computer, or Chrome on Android.'
        : 'Browsers only allow USB connections from a secure page (HTTPS or localhost).'}</p>
      {children && <div className="foot"><span /><div className="foot-main">{children}</div></div>}
    </section>
  );
}
