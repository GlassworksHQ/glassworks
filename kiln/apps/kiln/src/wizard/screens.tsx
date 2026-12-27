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
import { Shards } from './Shards';
import { HomeAssistant, Panes, Radio, RadioNext, Wifi } from '../setup/steps';
import { eta, firingSteps, shownUpdates, undoCanFactoryReset, undoCanSkipRemove, undoDepth, undoDepths, undoGivenBack, type Setup, type WizardState, type DoneState } from './state';
import x from './screens.module.css';
import { Foot, TroubleReport } from '../components/Nav';
import { BrowserAsk, DriverNote, Hands, Instructions, Note, Progress, Usually, Wait, type ProgressRow } from '../components/Kit';
import { rich as frameRich } from '../device/rich';
import { useText } from '../i18n/I18n';
import { useKilnT } from '../i18n/kiln';
import { rich } from '../i18n/rich';
import { upperFirst } from '../i18n/made';

type P = { s: WizardState; session: Session; frame: KilnFrame };
/** The standard flow's screens (every frame's steps after its install): any frame's session, the frame as the flow reads it. */
type SP = { s: WizardState; session: StandardSession; frame: StandardFrame };


/**
 * 2 · Connect: the drawing, and beside it the frame's numbered steps to tick off (its `recoverySteps`), so both fit the
 * first screen. The picker opens inside the click.
 */
export function Connect({ s, session, frame }: P) {
  const t = useKilnT();
  const tx = useText();
  const os = useMemo(() => hostOs(), []);
  const driver = os === 'other' ? undefined : frame.drivers[os];
  const methods = frame.recoveryMethods;
  const [methodId, setMethodId] = useState(() => methods?.[0]?.id ?? '');
  const method = methods?.find((m) => m.id === methodId) ?? methods?.[0];
  const steps = method ? method.steps : frame.recoverySteps;
  const showRecovery = method ? !!method.showRecovery : true;
  const pads = !!frame.recovery.button?.bridge;
  const uart = frame.recovery.uart;
  const note = method?.note ?? frame.recoveryNote;
  const undo = s.flow === 'undo';
  const depth = undo ? undoDepth(s.undo, frame) : undefined;
  const wipes = depth === 'factory' && !!frame.wayBack?.wipe;
  const the = frame.the ?? `the ${frame.short}`;
  const adbLoader = method?.action === 'adb-loader';
  const restarted = s.loaderRestart?.phase === 'ok';
  const needsAdbRestart = adbLoader && !(undo && s.undo.inRecovery) && !restarted;
  const restartBusy = s.loaderRestart?.phase === 'busy';
  const selectMethod = (id: string) => {
    setMethodId(id);
    if (s.loaderRestart) session.store.dispatch({ type: 'loader-restart', state: undefined });
  };
  return (
    <section className="card" aria-labelledby="h">
      <h2 id="h">{t('connect.title')}</h2>
      <p className="lede">{undo
        ? (wipes ? t('connect.undo.wipes') : t('connect.undo.keep'))
        : frame.recipe.fel.checkpoint ? t('connect.install.checkpoint')
        : t('connect.install', { the: frame.the ?? `the ${frame.short}` })}</p>
      {undo && s.undo.appsBack && <Note tone="ok" title={frame.undo.giveBack.back} />}
      {undo && s.undo.appsBack && s.undo.inRecovery && (
        <Note tone="info" title={upperFirst(t('connect.undo.inRecovery', { the }))}>
          {rich(t, 'connect.undo.inRecoveryBody', { pick: <code>{frame.felPick}</code> })}
        </Note>
      )}
      {undo && !s.undo.appsBack && s.undo.tried && (
        <Note tone="info" title={s.undo.skipped ? t('connect.undo.skipped', { app: frame.app }) : t('connect.undo.notRemoved', { app: frame.app })}>
          {wipes ? t('connect.undo.resetRemoves', { app: frame.app }) : t('connect.undo.stillRestores', { app: frame.app, the })}
        </Note>
      )}
      {/* how long the whole install takes, from the frame's words, in the same line as a choice card's */}
      {!undo && <Usually time={frame.time?.total} />}
      {methods && methods.length > 1 && (
        <RadioGroup.Root className="list" value={method?.id ?? ''} onValueChange={selectMethod} aria-label={t('connect.method.label')} disabled={!!s.busy || restartBusy}>
          {methods.map((m) => (
            <RadioGroup.Item key={m.id} value={m.id} className="opt">
              <span className="rd" />
              <span className="t"><span>{m.title}</span><small>{m.detail}</small></span>
            </RadioGroup.Item>
          ))}
        </RadioGroup.Root>
      )}
      {note && (
        <Note tone="info" title={note.title}>
          {note.body}
          {note.link && <>{' '}<a className="link" href={note.link.href} target="_blank" rel="noopener">{note.link.text}</a></>}
        </Note>
      )}
      <DriverNote os={os} line={driver} guide={frame.help.drivers} />
      {steps?.length
        ? (showRecovery
          ? <div className="howto">
              <div className="howto-art"><Recovery data={frame.recovery} /></div>
              <Instructions steps={steps.map((x) => frameRich(x))} label={t('connect.steps')} />
            </div>
          : <Instructions steps={steps.map((x) => frameRich(x))} label={t('connect.steps')} />)
        : <Recovery data={frame.recovery} />}
      {s.loaderRestart?.phase === 'busy' && (
        <Note tone="info" title={t('connect.adbLoader.busyTitle')}>
          {rich(t, 'connect.adbLoader.busyBody', { pick: <code>{frame.asks.connect.pick}</code>, the })}
        </Note>
      )}
      {s.loaderRestart?.phase === 'ok' && (
        <Note tone="ok" title={upperFirst(t('connect.adbLoader.okTitle', { the }))}>
          {rich(t, 'connect.adbLoader.okBody', { pick: <code>{frame.felPick}</code> })}
        </Note>
      )}
      {s.loaderRestart?.phase === 'err' && (
        <Note tone="bad" title={t('connect.adbLoader.errTitle')}>
          {s.loaderRestart.message ? tx(s.loaderRestart.message) : ''}
        </Note>
      )}
      {!undo && s.changed && <Note tone="info">{s.changed === 'unknown' ? t('connect.changed.unknown') : t('connect.changed.earlier')}</Note>}
      <BrowserAsk listed={needsAdbRestart ? frame.asks.connect.pick : frame.felPick} short={frame.short} the={frame.the ?? `the ${frame.short}`}>
        {needsAdbRestart
          ? rich(t, 'connect.adbLoader.ask', { pick: <code>{frame.asks.connect.pick}</code>, loader: <code>{frame.felPick}</code> })
          : rich(t, 'connect.ask', { pick: <code>{frame.felPick}</code> })}
      </BrowserAsk>
      <LastRun />
      <BuiltOn credits={stepCredits(frame.id, frame.credits, undo ? ['boot'] : undefined)} />
      <Foot back={undo && s.undo.appsBack ? { run: () => void session.click('undo', () => session.openUndo()) } : undefined} busy={!!s.busy || restartBusy}>
        <span className="links">
          <Dialog.Root>
            <Dialog.Trigger className="btn ghost">{t('connect.photo')}</Dialog.Trigger>
            <Dialog.Portal>
              <Dialog.Overlay className="overlay" />
              <Dialog.Content className="sheet" style={{ width: 'min(640px, calc(100vw - 32px))' }}>
                <Dialog.Title asChild><h3>{uart ? t('connect.photo.uart', { label: uart.label }) : pads ? t('connect.photo.pads') : t('connect.photo.title')}</h3></Dialog.Title>
                <img className="photo" src={frame.photo.src} width={frame.photo.width} height={frame.photo.height} alt={frame.photoAlt} />
                <Dialog.Description>{uart
                  ? uart.what
                  : pads
                    ? t('connect.photo.padsLook')
                    : frame.recovery.cover ? t('connect.photo.lookCover', { what: frame.recovery.button?.what ?? '' }) : t('connect.photo.look', { what: frame.recovery.button?.what ?? '' })}</Dialog.Description>
                <Dialog.Close className="btn ghost">{t('common.close')}</Dialog.Close>
              </Dialog.Content>
            </Dialog.Portal>
          </Dialog.Root>
          {needsAdbRestart && (
            <button type="button" className="btn ghost" disabled={!!s.busy || restartBusy} onClick={() => void session.click('connect', () => session.connectFel())}>{t('connect.adbLoader.already')}</button>
          )}
          {adbLoader && restarted && (
            <button type="button" className="btn ghost" disabled={!!s.busy || restartBusy} onClick={() => void session.click('restart-loader', () => session.restartToLoader())}>{t('connect.adbLoader.button')}</button>
          )}
          {/* an earlier attempt changed the panel (a reload mid-write): going back is as near as installing again */}
          {!undo && s.changed && s.changed !== 'unknown' && <button type="button" className="btn ghost" disabled={!!s.busy || restartBusy} onClick={() => void session.click('undo', () => session.openUndo())}>{t('common.undoWithBackup')}</button>}
        </span>
        {needsAdbRestart
          ? <button type="button" className="btn ember" disabled={!!s.busy || restartBusy} onClick={() => void session.click('restart-loader', () => session.restartToLoader())}>{t('connect.adbLoader.button')}</button>
          : <button type="button" className="btn ember" disabled={!!s.busy || restartBusy} onClick={() => void session.click('connect', () => session.connectFel())}>{t('common.connect')}</button>}
      </Foot>
    </section>
  );
}

/** 3 · Your turn: a sheet over the step when the browser needs a click. */
export function YourTurn({ s, session, asks, the = 'the panel' }: { s: WizardState; session: StandardSession; asks: Partial<Record<AskKind, AskCopy>>; the?: string }) {
  const t = useKilnT();
  const tx = useText();
  const ask = s.ask;
  const copy = ask && asks[ask.kind];
  return (
    <Dialog.Root open={!!ask}>
      <Dialog.Portal>
        <Dialog.Overlay className="overlay" />
        <Dialog.Content className="sheet confirmation" onEscapeKeyDown={(e) => e.preventDefault()} onPointerDownOutside={(e) => e.preventDefault()}>
          {copy && <>
            <span className="label"><span className="pulse" />{t('wizard.yourTurn')}</span>
            <Dialog.Title asChild><h3>{copy.title}</h3></Dialog.Title>
            <Dialog.Description>{copy.body} {t('ask.modeChanged')}</Dialog.Description>
            <div className="confirm-pick"><span>{t('ask.pickDevice')}</span><code>{copy.pick}</code></div>
            <button type="button" className="btn ember pulsing" disabled={ask.busy} onClick={() => void session.asks.click()}>{t('ask.choose', { the })}</button>
            {ask.busy && <p className="status work" role="status">{t('ask.selecting', { the })}</p>}
            {ask.error && <p className="status err" role="alert">{tx(ask.error)}</p>}
            {/* set-up's connect only: after a reload with the device off, the person isn't stuck in the sheet */}
            {ask.kind === 'connect' && !ask.busy && session.asks.declinable() && <button type="button" className="link" onClick={() => session.asks.decline()}>{t('ask.notNow')}</button>}
          </>}
        </Dialog.Content>
      </Dialog.Portal>
    </Dialog.Root>
  );
}

function TechLog({ s }: { s: WizardState }) {
  const t = useKilnT();
  const [open, setOpen] = useState(false);
  return (
    <Collapsible.Root open={open} onOpenChange={setOpen} className="tech">
      <Collapsible.Trigger className="link">{open ? t('log.hide') : t('log.show')}</Collapsible.Trigger>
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
        <pre className="rawlog">{[...s.log].reverse().join('\n') || t('log.empty')}</pre>
      </Collapsible.Content>
    </Collapsible.Root>
  );
}

/** 4 · Install: the firing. Every step with its mark and its word, what the person does (nothing), the log on request. */
export function Firing({ s, session, frame }: P) {
  const t = useKilnT();
  const tx = useText();
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => { const tick = setInterval(() => setNow(Date.now()), 1000); return () => clearInterval(tick); }, []);
  const writesLoader = !!frame.recipe.fel.writes;
  const steps = firingSteps(s, frame.short, writesLoader);
  const at = steps.findIndex((m) => !m.done);
  const undo = s.flow === 'undo';
  // how long a step usually takes, where the frame's words say: the restart is the install's first boot
  const time = (m: (typeof steps)[number]) => (!undo && m.step ? frame.time?.steps?.[m.step] : undefined);
  const rows: ProgressRow[] = steps.map((m, i) => ({ id: m.text, label: tx(m.text), state: m.done ? 'done' : i === at ? (s.ask ? 'turn' : 'now') : 'next', ...(time(m) ? { time: time(m) } : {}) }));
  return (
    <section className="card" aria-labelledby="h">
      <h2 id="h">{undo ? t('undo.restoring.title') : t('firing.title')}</h2>
      {!s.ask && <Hands the={frame.the ?? `the ${frame.short}`} />}
      <Progress rows={rows} label={tx(s.progress.title)} overall={s.progress.overall} aside={s.ask ? undefined : tx(eta(s, now))} />
      {/* what keeps the person safe while it writes (issue 672): the backup comes first, and every write is read back */}
      <Note tone={!undo && (s.progress.phase === 'boot' || s.progress.phase === 'backup') ? 'info' : 'ok'}>{undo ? t('firing.note.undo')
        : frame.recipe.fel.checkpoint && (s.progress.phase === 'boot' || s.progress.phase === 'backup') ? t('firing.note.checkpoint')
        : s.progress.phase === 'boot' || s.progress.phase === 'backup' ? t('firing.note.backup', { short: frame.short })
        : t('firing.note.saved')}</Note>
      {!undo && s.backupSavedThisRun && s.backup && (
        <div className={x.step} role="group" aria-label={t('firing.savedBackup')}>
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
const ROWS: { id: Row; text: (t: T, app: string) => string }[] = [
  { id: 'kiosk', text: (t, app) => t('app.row.kiosk', { app }) },
  { id: 'home', text: (t) => t('app.row.home') },
  { id: 'keyboard', text: (t) => t('app.row.keyboard') },
  { id: 'prefs', text: (t) => t('app.row.prefs') },
  { id: 'start', text: (t) => t('app.row.start') },
];
type T = ReturnType<typeof useKilnT>;
const rowOf = (p: AppPhase): Row => (p.step === 'apk' ? (p.apk as Row) : p.step);

/**
 * `update`: the app was on the panel already. Then `pm install -r` stops it while it runs, it comes
 * back, and the end of dex2oat restarts it again (web-installer.md §7.1 in the frame's research). A first
 * install has no app running, so nothing there is said to restart.
 */
function nowSays(t: T, p: AppPhase, update: boolean): { sub?: string; note?: string } {
  if (p.step === 'apk' && p.stage === 'copy') return { sub: `${t('app.now.copying')}${p.pct === undefined ? '' : ` · ${p.pct}%`}` };
  if (p.step === 'apk' && p.apk === 'kiosk') {
    return { sub: t('app.now.optimizing'), note: update ? t('app.now.restarts') : undefined };
  }
  if (p.step === 'apk') return { sub: t('app.now.installing') };
  return {};
}

function Installing({ frame, setup }: { frame: Pick<StandardFrame, 'app'>; setup: Extract<Setup, { phase: 'settings' }> }) {
  const t = useKilnT();
  const seen = setup.installing ?? [];
  const now = seen.at(-1);
  const reached = new Set(seen.map(rowOf));
  const cur = now ? ROWS.findIndex((r) => r.id === rowOf(now)) : 0;
  // the keyboard row while it is still to come, if asked for; one passed without an install is left out. Applying the
  // settings to an app already on (`apply`) has only their row.
  const rows = setup.apply ? ROWS.filter((r) => r.id === 'prefs')
    : ROWS.filter((r, i) => r.id !== 'keyboard' || reached.has('keyboard') || (setup.chosen?.keyboard !== false && i > cur));
  const at = rows.findIndex((r) => r.id === ROWS[cur]?.id);
  const { sub, note } = now ? nowSays(t, now, setup.update) : {};
  // the list changes only its marks, which a live region doesn't read: say the step in words
  const says = [rows[at]?.text(t, frame.app), sub, note].filter(Boolean).join('. ').replace(/\.\./g, '.');
  return (
    <section className="card" aria-labelledby="h">
      <h2 id="h">{setup.apply ? t('app.settings.title') : setup.update ? t('app.updating', { app: frame.app }) : t('app.installing', { app: frame.app })}</h2>
      <Hands the="the panel">{t('app.hands')}</Hands>
      <Progress live={false} label={setup.apply ? t('app.settings.title') : t('app.installing', { app: frame.app })}
        rows={rows.map((r, i): ProgressRow => ({ id: r.id, label: r.text(t, frame.app), state: i < at ? 'done' : i === at ? 'now' : 'next', ...(i === at && sub ? { note: sub } : {}) }))} />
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
  const t = useKilnT();
  const tx = useText();
  const here = typeof navigator === 'undefined' ? 'en-US' : navigator.language || 'en-US';
  const locales = useMemo(() => {
    const tags = [...LOCALES];
    if (/^[a-z]{2,3}-[A-Z]{2}$/.test(here) && !tags.includes(here)) tags.push(here);
    const names = new Intl.DisplayNames([here], { type: 'language' });
    return tags.map((tag) => ({ tag, n: names.of(tag) ?? tag })).sort((a, b) => a.n.localeCompare(b.n, here));
  }, [here]);
  const tzHere = Intl.DateTimeFormat().resolvedOptions().timeZone;
  const tzs = useMemo(zones, []);
  const was = setup.chosen;
  const [locale, setLocale] = useState(() => was ? was.locale ?? '' : (LOCALES.includes(here) ? here : LOCALES.find((tag) => tag.split('-')[0] === here.split('-')[0]) ?? ''));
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
      <h2 id="h">{setup.update && !setup.apply ? t('app.update.title', { app: frame.app }) : t('app.settings.title')}</h2>
      <p className="lede">{setup.update && !setup.apply ? t('app.update.lede') : t('app.settings.lede')}</p>
      <div className="fields">
        <label className="field"><span>{t('app.settings.language')}</span>
          <select className="select" value={locale} onChange={(e) => setLocale(e.target.value)} disabled={busy}>
            <option value="">{t('app.settings.leave')}</option>
            {locales.map(({ tag, n }) => <option key={tag} value={tag}>{n} ({tag})</option>)}
          </select>
        </label>
        <label className="field"><span>{t('app.settings.timeZone')}</span>
          <select className="select" value={tz} onChange={(e) => setTz(e.target.value)} disabled={busy}>
            <option value="">{t('app.settings.leave')}</option>
            {tzs.map((z) => <option key={z} value={z}>{z.replace(/_/g, ' ')}</option>)}
          </select>
        </label>
      </div>
      <div className="spread">
        <RadioGroup.Root className="seg" value={clock} onValueChange={setClock} aria-label={t('app.settings.clock')} disabled={busy}>
          <RadioGroup.Item value="12">{t('app.settings.12h')}</RadioGroup.Item>
          <RadioGroup.Item value="24">{t('app.settings.24h')}</RadioGroup.Item>
        </RadioGroup.Root>
        {offersKeyboard && !setup.apply && <label className="check"><input type="checkbox" checked={keyboard} onChange={(e) => setKeyboard(e.target.checked)} disabled={busy} /> {t('app.settings.keyboard')}</label>}
      </div>
      {setup.error && <p className="status err" role="alert">{tx(setup.error)}</p>}
      <Foot>
        {setup.apply ? <span /> : <span className="small">{t('app.settings.takes')}</span>}
        <button type="button" className="btn ember" disabled={busy || !!s.busy}
          onClick={() => void session.click('install-app', () => session.installApp({ locale: locale || undefined, timezone: tz || undefined, clock24: clock === '24', keyboard }))}>
          {setup.apply ? t('common.continue') : setup.update ? t('app.update.go') : t('app.install', { app: frame.app })}
        </button>
      </Foot>
    </section>
  );
}

export function Waiting({ setup }: { setup: Extract<Setup, { phase: 'waiting' }> }) {
  const t = useKilnT();
  const tx = useText();
  // the note is made in English (made.ts), whatever the language shown
  const connecting = /^Connecting\b/.test(setup.note);
  return (
    <section className="card" aria-labelledby="h">
      <h2 id="h">{connecting ? t('waiting.connecting') : t('waiting.starting')}</h2>
      <Wait what={tx(setup.note)} typical={setup.typical} note={t('waiting.note')} />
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
    case 'shards': return <Shards busy={!!p.s.busy} steps={p.session} setup={setup} />;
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
  const t = useKilnT();
  return (
    <div className="well">
      <span className="grow"><span>{t('done.manage', { the })}</span><span className="small"><code>{href}</code></span></span>
      <a className="btn ghost" href={href} target="_blank" rel="noopener">{t('done.manage.open')}</a>
    </div>
  );
}

function BackupDownload({ backup, session, stopped = false }: {
  backup: NonNullable<DoneState['backup']>;
  session: StandardSession;
  stopped?: boolean;
}) {
  const t = useKilnT();
  const tx = useText();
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
          <span id="backup-info">{tx(backup.info)}</span>
        </div>
        <button type="button" className={stopped || backup.diagnostic ? 'btn ghost' : 'btn ember'} disabled={preparing} aria-describedby="backup-info" onClick={() => { void saveBackup(); }}>
          <svg width="17" height="17" viewBox="0 0 24 24" aria-hidden="true" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round">
            <path d="M12 3v12m-5-5 5 5 5-5M4 16v4h16v-4" />
          </svg>
          {preparing ? t('backup.preparing') : backup.diagnostic ? t('backup.downloadDiagnostic') : stopped ? t('backup.download') : t('backup.downloadZip')}
        </button>
      </div>
      <p className="small">{tx(backup.hint)}{!stopped && !backup.diagnostic && <> {rich(t, 'backup.restore', { undo: <b>{t('backup.undo')}</b>, choose: <b>{t('backup.choose')}</b> })}</>}</p>
      {error && <p role="alert" className="status err">{backup.diagnostic ? t('backup.failedDiagnostic') : t('backup.failed')}</p>}
      {preview && <p role="status" className="small">{t('backup.demo')}</p>}
      {backup.error && <p className="status err" role="alert">{tx(backup.error)}</p>}
    </>
  );
}

/**
 * 7 · Done: in one line. The backup is one row whose download is the ember action; undo is a link. `children`: what a
 * frame's own install left to say (a device frame's page), under the standard flow's lines.
 */
export function Done({ s, session, frame, children }: SP & { children?: ReactNode }) {
  const t = useKilnT();
  const tx = useText();
  const d = s.done!;
  return (
    <section className="card" aria-labelledby="h">
      <Outcome>{tx(d.title)}</Outcome>
      {/* with a backup, two steps in order (issue 672): keep the backup first, then Home Assistant */}
      {d.backup ? <>
        <div className={x.step} role="group" aria-labelledby="backup-h">
          <h3 id="backup-h">{t('done.backup.title')}</h3>
          <BackupDownload backup={d.backup} session={session} />
        </div>
        <div className={x.step} role="group" aria-labelledby="next-h">
          <h3 id="next-h">{t('done.next.title')}</h3>
          <p className="lede">{tx(d.body)}</p>
        </div>
      </> : <p className="lede">{tx(d.body)}</p>}
      {d.updates && <SilentUpdates words={shownUpdates(d, frame.silent) ?? null} />}
      {!!d.otherLaunchers?.length && (
        <Note tone="turn" title={t('done.launchers.title', { app: frame.app })}>
          {rich(t, 'done.launchers.body', { apps: <code>{d.otherLaunchers.join(', ')}</code> })}
        </Note>
      )}
      {children}
      {d.managePage && <ManagePageRow href={d.managePage} the={`the ${frame.short}`} />}
      {s.flow === 'install' && <BuiltOn credits={stepCredits(frame.id, frame.credits)} />}
      {s.flow === 'install' && <StarOnGitHub />}
      <Foot back={null}>
        {s.flow === 'install' && session.canUndo ? <button type="button" className="btn ghost" onClick={() => void session.undo()}>{t('done.undo')}</button> : <span />}
        <Link className={`btn ${d.backup ? 'ghost' : 'ember'}`} href="/">{t('done.backToKiln')}</Link>
      </Foot>
    </section>
  );
}

/**
 * 8a · Undo step 1 (Backup): choose how to restore and confirm which backup to use. Nothing touches the panel yet;
 * Continue checks the backup and moves to Remove Glassworks (or straight to Recovery if that step is already done).
 */
export function Undo({ s, session, frame }: P) {
  const t = useKilnT();
  const tx = useText();
  const u = s.undo;
  const file = useRef<HTMLInputElement>(null);
  const depths = undoDepths(frame);
  const depth = undoDepth(u, frame);
  const the = frame.the ?? `the ${frame.short}`;
  const refused = u.note?.kind === 'err' && !u.note.usable;
  return (
    <section className="card" aria-labelledby="h">
      <h2 id="h">{t('undo.title')}</h2>
      <p className="lede">{depths.length > 1
        ? t('undo.lede', { the })
        : t('undo.ledeOne', { detail: frame.undo[depth].detail, the })}</p>
      {depths.length > 1 && (
        <RadioGroup.Root className="list" value={depth} onValueChange={(v) => session.store.dispatch({ type: 'undo', patch: { depth: v as UndoDepth } })} aria-label={t('undo.option')}>
          {depths.map((d) => (
            <RadioGroup.Item key={d} value={d} className="opt"><span className="rd" /><span className="t"><span>{frame.undo[d].title}</span><small>{frame.undo[d].detail}</small></span></RadioGroup.Item>
          ))}
        </RadioGroup.Root>
      )}
      {u.source === 'browser' && u.inBrowser ? (
        <div className="well">
          <span className="grow"><span>{u.locked ? t('undo.backup.locked') : t('undo.backup.browser')}</span><span className="small">{tx(u.inBrowser)}</span></span>
          <button type="button" className="btn ghost" onClick={() => session.downloadUndoBackup()}>{t('undo.backup.download')}</button>
        </div>
      ) : u.source === 'file' && u.ready && u.file ? (
        <div className="well">
          <span className="grow"><span>{u.locked ? t('undo.backup.locked') : t('undo.backup.file')}</span><span className="small">{tx(u.file)}</span></span>
        </div>
      ) : u.checking ? (
        <Note tone="info" title={t('undo.backup.checking')}>{tx(u.file)}</Note>
      ) : u.source === 'file' && u.file ? (
        <Note tone="bad" title={t('undo.backup.badFile')}>{tx(u.file)}</Note>
      ) : !u.note ? (
        <Note tone="info" title={t('undo.backup.none.title')}>{t('undo.backup.none.body')}</Note>
      ) : null}
      {u.note && (
        <Note tone={refused ? 'bad' : u.note.kind === 'ok' ? 'ok' : 'info'} title={tx(u.note.title)}>
          {tx(u.note.sub)}
          {u.note.link && <>{' '}<a className="link" href={u.note.link.href} target="_blank" rel="noopener">{tx(u.note.link.text)}</a></>}
        </Note>
      )}
      <input ref={file} type="file" accept=".zip" hidden onChange={(e) => { const f = e.target.files?.[0]; if (f) void session.undoFromFile(f); }} />
      <Foot back={{ href: '/' }} busy={!!s.busy}>
        {/* the panel was changed against this backup: no other may be picked now */}
        {u.locked ? <span /> : <span className="links">
          {u.source === 'file' && u.inBrowser && <button type="button" className="btn ghost" disabled={u.checking || !!s.busy} onClick={() => void session.undoFromBrowser()}>{t('undo.backup.useBrowser')}</button>}
          <button type="button" className="btn ghost" disabled={u.checking || !!s.busy} onClick={() => file.current?.click()}>{u.source === 'file' ? t('undo.backup.another') : t('undo.backup.choose')}</button>
        </span>}
        <button type="button" className="btn ember" disabled={!u.ready || u.checking || !!s.busy || refused} onClick={() => void session.click('undo-continue', () => session.undoContinue())}>
          {t('common.continue')}
        </button>
      </Foot>
      <p className="small">{rich(t, 'undo.cli', { cli: <code>{frame.help.undoCli}</code> })}</p>
    </section>
  );
}

/**
 * 8b · Undo step 2 (Remove Glassworks): connect to the running panel over adb to remove Glassworks and turn the
 * maker's apps back on, before recovery mode. The browser's adb picker opens synchronously inside the click handler.
 */
export function UndoRemove({ s, session, frame }: P) {
  const t = useKilnT();
  const tx = useText();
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
        <Wait what={tx(u.note?.sub || words.giving)} note={t('undo.remove.keep', { the })} />
      </section>
    );
  }
  return (
    <section className="card" aria-labelledby="h">
      <h2 id="h">{t('undo.remove.title', { app: frame.app })}</h2>
      <p className="lede">{canGoOn ? t('undo.remove.canGoOn') : words.lede}</p>
      {u.note && (
        <Note tone={canGoOn ? 'turn' : u.note.kind === 'err' ? 'bad' : 'info'} title={tx(u.note.title)}>
          {tx(u.note.sub)}
          {u.note.link && <>{' '}<a className="link" href={u.note.link.href} target="_blank" rel="noopener">{tx(u.note.link.text)}</a></>}
        </Note>
      )}
      {!canGoOn && !(stopped && u.tried) && (
        <BrowserAsk listed={frame.asks.connect.pick} short={frame.short} the={the}>
          {rich(t, 'undo.remove.ask', { pick: <code>{frame.asks.connect.pick}</code> }, { the })}
        </BrowserAsk>
      )}
      {!canGoOn && canSkip && (
        <p className="small">{wipes ? t('undo.remove.skipWipes', { the, app: frame.app }) : t('undo.remove.skip', { the, app: frame.app })}</p>
      )}
      <Foot busy={!!s.busy}>
        {canGoOn ? (
          <>
            <button type="button" className="btn ghost" disabled={!!s.busy} onClick={() => void session.click('undo-remove', () => session.undoRemove())}>{t('common.tryAgain')}</button>
            <button type="button" className="btn ember" disabled={!!s.busy} onClick={() => void session.click('undo-continue', () => session.undoContinue())}>{t('undo.remove.toRecovery')}</button>
          </>
        ) : stopped && u.tried && canFactory ? (
          <>
            <button type="button" className="btn ghost" disabled={!!s.busy} onClick={() => void session.click('undo-factory', () => session.undoSwitchToFactory())}>{t('undo.remove.toFactory')}</button>
            <button type="button" className="btn ember" disabled={!!s.busy} onClick={() => void session.click('undo-remove', () => session.undoRemove())}>{t('common.tryAgain')}</button>
          </>
        ) : (
          <>
            {canSkip
              ? <button type="button" className="btn ghost" disabled={!!s.busy} onClick={() => void session.click('undo-skip', () => session.undoSkipRemove())}>{wipes ? t('undo.remove.skipButton') : stopped && u.tried ? t('undo.remove.bootOnly') : t('undo.remove.bootOnlyStart')}</button>
              : <span />}
            <button type="button" className="btn ember" disabled={!!s.busy} onClick={() => void session.click('undo-remove', () => session.undoRemove())}>
              {stopped ? t('common.tryAgain') : t('undo.remove.title', { app: frame.app })}
            </button>
          </>
        )}
      </Foot>
    </section>
  );
}

/** 9 · When something fails: what happened, whether anything was written, the most likely fix. */
/** `help`: the frame's help links; `frame`: the frame's recovery and driver help, shown when Connect failed. */
export function Failure({ s, session, help, frame }: { s: WizardState; session: StandardSession; help?: KilnFrame['help']; frame?: Pick<KilnFrame, 'drivers' | 'help' | 'recoveryHelp'> }) {
  const t = useKilnT();
  const tx = useText();
  const f = s.failure!;
  const [open, setOpen] = useState(false);
  const os = useMemo(() => hostOs(), []);
  const driver = f.connectHelp && frame && os !== 'other'
    ? (os === 'win' ? (frame.drivers.winHelp ?? frame.drivers.win) : frame.drivers.linux)
    : undefined;
  const recoveryHelp = f.connectHelp ? frame?.recoveryHelp : undefined;
  const retry = () => {
    if (s.flow === 'install' && f.at >= 3) void session.click('resume', () => session.route('resume'));
    else session.retryConnection();
  };
  return (
    <section className="card err" aria-labelledby="h" role="alert">
      <Outcome stopped>{tx(f.title)}</Outcome>
      {f.happened && f.fix ? <>
        {/* whether the device is safe, always first (docs/design/kiln/system.md, errors) */}
        <Note tone={f.wrote ? 'info' : 'ok'} role="status">{tx(f.happened)}</Note>
        <div className="fix" role="group" aria-labelledby="fix-h">
          <b id="fix-h">{t('failure.fix')}</b>
          <span>{tx(f.fix)}</span>
        </div>
      </> : <p className="lede">{tx(f.body)}</p>}
      {recoveryHelp && (
        <Note tone="info" title={recoveryHelp.title}>{recoveryHelp.body}</Note>
      )}
      <DriverNote os={os} line={driver} guide={frame?.help.drivers ?? help?.drivers} />
      {f.backup && (
        <div className={x.step} role="group" aria-label={t('failure.savedBackup')}>
          <BackupDownload backup={f.backup} session={session} stopped />
        </div>
      )}
      <Collapsible.Root open={open} onOpenChange={setOpen} className="tech">
        <Foot back={null}>
          <span className={x.helpActions}>
            <Collapsible.Trigger className="link">{open ? t('failure.lessHelp') : t('failure.moreHelp')}</Collapsible.Trigger>
            <TroubleReport />
          </span>
          <span className={x.recoveryActions}>
            {f.wrote && <button type="button" className="btn ghost" onClick={retry}>{t('common.tryAgain')}</button>}
            {f.wrote
              ? <button type="button" className="btn ember" onClick={() => void session.undo()}>{t('common.undoWithBackup')}</button>
              : <button type="button" className="btn ember" onClick={retry}>{t('common.tryAgain')}</button>}
          </span>
        </Foot>
        <Collapsible.Content className="more">
          <ol className="tips">{f.tips.map(([b, tip]) => <li key={b}><b>{tx(b)}</b> {tx(tip)}</li>)}</ol>
          {f.raw && <pre className="raw">{f.raw}</pre>}
          {help && !f.wrote && session.canUndo && (
            <button type="button" className="link" onClick={() => void session.undo()}>{t('common.undoWithBackup')}</button>
          )}
          {help && <p className="small">{rich(t, 'failure.cli', { cli: <code>{help.undoCli}</code>, guide: <a className="link" href={help.undo} target="_blank" rel="noopener">{t('failure.cli.guide')}</a> })}</p>}
          <TechLog s={s} />
        </Collapsible.Content>
      </Collapsible.Root>
    </section>
  );
}

/** The browser check, as a screen only when it fails. */
/** `children`: what else the frame offers without USB (a download from the device's own browser), as the card's foot. */
export function Browser({ children }: { children?: ReactNode } = {}) {
  const t = useKilnT();
  const secure = typeof window !== 'undefined' && isSecureContext;
  return (
    <section className="card err" aria-labelledby="h">
      <h2 id="h">{secure ? t('browser.title') : t('browser.https.title')}</h2>
      <p className="lede">{secure ? t('browser.body') : t('browser.https.body')}</p>
      {children && <div className="foot"><span /><div className="foot-main">{children}</div></div>}
    </section>
  );
}
