'use client';
// The wizard's screens (docs/design/kiln): one idea each, a short heading, at most one line under
// it, one ember button. They read the state and call the session; none keeps hardware state.
import * as Collapsible from '@radix-ui/react-collapsible';
import * as Dialog from '@radix-ui/react-dialog';
import * as RadioGroup from '@radix-ui/react-radio-group';
import { paneById } from '@glassworks/frame-card';
import type { DetectedFrame } from '@glassworks/frames/catalog';
import { fmtSize, parseBackupDate } from '@glassworks/kiln-core';
import Link from 'next/link';
import { BuiltOn, stepCredits } from '../components/Credit';
import { StarOnGitHub } from '../components/StarOnGitHub';
import { LastRun } from '../components/LastRun';
import { useEffect, useMemo, useReducer, useRef, useState, type CSSProperties, type ReactNode } from 'react';
import type { AppPhase, AskCopy, AskKind, BackupMeta, Heard, KilnFrame, UndoDepth } from '@glassworks/kiln-core';
import type { StandardFrame } from '../standard/frame';
import { withBase } from '../basePath';
import { registry } from './registry';
import { ROUTES } from './routes';
import { describeBackup, type StandardSession } from '../standard/session';
import type { Session } from './session';
import { Shards } from './Shards';
import { HomeAssistant, Panes, Radio, RadioNext, Wifi } from '../setup/steps';
import { eta, firingSteps, shownUpdates, undoCanFactoryReset, undoCanSkipRemove, undoDepth, undoDepths, undoGivenBack, undoRadioHeld, type Setup, type WizardState, type DoneState } from './state';
import x from './screens.module.css';
import { reportAvailability, ReportStop, StoppedAgain, useStop } from '../report/CheckDetails';
import { useVersionCheck } from './VersionCheck';
import type { StartupScreen } from './diagnosis';
import { BackButton, Foot, TroubleReport } from '../components/Nav';
import { BrowserAsk, DriverNote, Hands, Instructions, Note, Progress, Usually, Wait, clock, noteLook, type ProgressRow } from '../components/Kit';
import { WindowsUsb } from '../components/WindowsUsb';
import { rich as frameRich } from '../device/rich';
import { useLanguage, useText } from '../i18n/I18n';
import { useKilnT } from '../i18n/kiln';
import { useSetupT } from '../i18n/setup';
import { rich } from '../i18n/rich';
import { upperFirst } from '../i18n/made';
import { Installed, type HomeActions } from './Installed';
import { PanelsToCompare } from '../components/WrongPanel';
import { pickerHref } from './wrongChip';
import {
  backupHint,
  canProveOriginal,
  detectClientOs,
  doneTitle,
  failureAdvice,
  firingSafetyNote,
  hasUniqueLoaderPick,
  isConnectNotFound,
  isIdentifying,
  notFoundStepTexts,
  undoTruth,
  type ClientOs,
  type TruthFrame,
} from './truth';

export { detectClientOs, hasUniqueLoaderPick, isConnectNotFound, isIdentifying, notFoundStepTexts, type ClientOs };

type P = { s: WizardState; session: Session; frame: KilnFrame };
/** The standard flow's screens (every frame's steps after its install): any frame's session, the frame as the flow reads it. */
type SP = { s: WizardState; session: StandardSession; frame: StandardFrame };

/** Calculated remaining time from progress data alone (never splitting a translated string on punctuation). */
function remainingTimeText(t: ReturnType<typeof useKilnT>, s: WizardState, now: number): string {
  const { overall, started } = s.progress;
  if (!started) return '';
  const elapsed = (now - started) / 1000;
  if (overall < 0.08 || overall >= 0.97 || elapsed < 20) return '';
  const left = (elapsed / overall) * (1 - overall);
  if (left > 90) return t('firing.eta.minutesLeft', { min: Math.round(left / 60) });
  if (left > 15) return t('firing.eta.underMinuteLeft');
  return '';
}

/** True during the brief post-connect handoff before backup/flash progress starts, when nothing has changed yet. */
export function isFoundState(s: WizardState, writesLoader: boolean): boolean {
  return (
    s.screen === 'firing' &&
    s.flow === 'install' &&
    s.heard === undefined &&
    !s.ask &&
    !s.changed &&
    !s.wrote &&
    !s.touched &&
    !s.backupSavedThisRun &&
    s.progress.phase === 'boot' &&
    s.progress.overall > 0 &&
    s.progress.overall < (writesLoader ? 0.015 : 0.05)
  );
}

function RemovalResult({ note }: { note: NonNullable<WizardState['undo']['removal']> }) {
  const tx = useText();
  return <Note tone={note.kind === 'ok' ? 'ok' : 'turn'} title={tx(note.title)}>{tx(note.sub)}</Note>;
}

/**
 * 2 · Connect: numbered tickable steps on the Uplight ground beside the recovery stage.
 * While WebUSB's device picker is open (`s.busy === 'connect'` or `loaderRestart.phase === 'busy'`),
 * switches to the dedicated Waiting view showing the browser's device list mockup.
 */
export function Connect({ s, session, frame, base, onShowRecovery }: P & { base?: string; onShowRecovery?: (show: boolean) => void }) {
  const t = useKilnT();
  const tx = useText();
  const methods = frame.recoveryMethods;
  const methodId = s.recoveryMethod;
  const setMethodId = (id: string) => { session.store.dispatch({ type: 'recovery-method', id }); };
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
  const [os, setOs] = useState<ClientOs>('other');
  useEffect(() => { setOs(detectClientOs()); }, []);
  // Windows leaves a device without a driver out of the browser's list, so on a frame that always needs one the setup is
  // the last step before Connect. Not where a serial port is picked first: WinUSB would take it away. Nor while the list
  // asks for the device still in Android, or it restarts from there: Zadig has nothing to show yet.
  const restartBusy = s.loaderRestart?.phase === 'busy';
  const winUsb = os === 'win' && !uart && !restartBusy ? frame.drivers.winUsb : undefined;
  const listedSteps = [
    ...(steps ?? []).map((step) => frameRich(step)),
    ...(winUsb ? [<WindowsUsb key="win-usb" setup={winUsb} the={the} guide={frame.help.drivers} />] : []),
  ];
  const adbLoader = method?.action === 'adb-loader';
  const restarted = s.loaderRestart?.phase === 'ok';
  const autoRecovery = Boolean(undo && s.undo.appsBack && s.undo.inRecovery && !s.undo.resetWaiting);
  const [manualOpen, setManualOpen] = useState(false);
  useEffect(() => {
    if (!autoRecovery) setManualOpen(false);
  }, [autoRecovery]);
  const effectiveShowRecovery = autoRecovery && !manualOpen ? false : showRecovery;
  const needsAdbRestart = adbLoader && !(undo && s.undo.inRecovery) && !restarted;
  const waitingForBrowser = s.busy === 'connect' || restartBusy;

  useEffect(() => {
    onShowRecovery?.(effectiveShowRecovery);
  }, [effectiveShowRecovery, onShowRecovery]);

  // again when the browser's list opens: a look-up that failed gets a second try
  useEffect(() => {
    if (!undo) session.checkBeta();
  }, [undo, session, waitingForBrowser]);

  useEffect(() => {
    if (!session.simulated || !methods?.length) return;
    const wanted = new URLSearchParams(window.location.search).get('method');
    if (wanted && methods.some((m) => m.id === wanted)) setMethodId(wanted);
  }, [session.simulated, methods]);

  const selectMethod = (id: string) => {
    setMethodId(id);
    const next = methods?.find((m) => m.id === id) ?? methods?.[0];
    if (next && (!autoRecovery || manualOpen)) onShowRecovery?.(!!next.showRecovery);
    if (s.loaderRestart) session.store.dispatch({ type: 'loader-restart', state: undefined });
  };

  if (waitingForBrowser) {
    const listed = restartBusy ? frame.asks.connect.pick : frame.felPick;
    const isSerial = Boolean(uart && !restartBusy);
    const hideManualInWaiting = autoRecovery && !manualOpen && !restartBusy;
    const pickGuidance = restartBusy
      ? rich(t, 'connect.adbLoader.busyBody', { pick: <code>{frame.asks.connect.pick}</code> }, { the })
      : uart
        ? rich(t, 'connect.waiting.pickUart', { pick: <code>{listed}</code> }, { the })
        : (adbLoader || autoRecovery)
          ? rich(t, 'connect.waiting.pickAdb', { pick: <code>{listed}</code> })
          : pads
            ? rich(t, 'connect.waiting.pickBridge', { pick: <code>{listed}</code> })
            : rich(t, 'connect.waiting.pickButton', { pick: <code>{listed}</code> });
    return (
      <section className="card" aria-labelledby="h">
        <p className={x.eyebrow}>
          <i className={`${x.dot} ${x.dotWarn} ${x.dotPulse}`} aria-hidden="true" />
          {restartBusy ? t('connect.adbLoader.busyTitle') : t('connect.waiting.eyebrow')}
        </p>
        <h1 id="h">{isSerial ? t('connect.waiting.title.serial') : t('connect.waiting.title')}</h1>
        <p className="lede">
          {undo
            ? (wipes ? t('connect.undo.wipes') : t('connect.undo.keep'))
            : restartBusy
              ? rich(t, 'connect.adbLoader.busyBody', { pick: <code>{frame.asks.connect.pick}</code> }, { the })
              : isSerial
                ? t('connect.waiting.lede.serial')
                : t('connect.waiting.lede')}
        </p>
        {!undo && s.releaseBeta && <p className="small">{t('release.beta')}</p>}
        {!hideManualInWaiting && note && (
          <Note {...noteLook(note)} title={note.title}>
            {note.body}
            {note.link && <>{' '}<a className="link" href={note.link.href} target="_blank" rel="noopener">{note.link.text}</a></>}
          </Note>
        )}
        <div className={x.waitingAsk}>
          <BrowserAsk listed={listed} short={frame.short} the={the}>
            {pickGuidance}
          </BrowserAsk>
        </div>
        {!hideManualInWaiting && listedSteps.length ? (
          <ol className={x.waitingSteps} aria-label={t('connect.steps')}>
            {listedSteps.map((step, idx) => (
              <li key={idx}>
                <span className={x.waitingStepNum} aria-hidden="true">{idx + 1}</span>
                <div>{step}</div>
              </li>
            ))}
          </ol>
        ) : null}
        <div className={x.connectActs}>
          <button type="button" className="btn ghost" disabled aria-disabled="true">
            {t('connect.waiting.button')}
          </button>
        </div>
        <div className={x.footRow}>
          {!undo && !s.changed && <span className="small">{t('connect.waiting.nothingWritten')}</span>}
          <span className={x.footSpacer} />
          {session.simulated && (
            <button
              type="button"
              className={x.quietLink}
              onClick={() => {
                session.store.dispatch({ type: 'busy', busy: undefined });
                session.store.dispatch({ type: 'loader-restart', state: undefined });
              }}
            >
              {t('connect.backToSteps')}
            </button>
          )}
        </div>
      </section>
    );
  }

  const manualRecovery = (
    <>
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
        <Note {...noteLook(note)} title={note.title}>
          {note.body}
          {note.link && <>{' '}<a className="link" href={note.link.href} target="_blank" rel="noopener">{note.link.text}</a></>}
        </Note>
      )}
      {listedSteps.length ? (
        <div className={x.ticksWrap}>
          <Instructions key={`${frame.id}:${method?.id ?? ''}:${winUsb?.id ?? ''}`} steps={listedSteps} label={t('connect.steps')} />
        </div>
      ) : null}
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
      {autoRecovery && adbLoader && (
        <div className="row">
          <button type="button" className="btn ghost" disabled={!!s.busy || restartBusy} onClick={() => { void session.click('restart-loader', () => session.restartToLoader()); }}>
            {t('connect.adbLoader.button')}
          </button>
        </div>
      )}
    </>
  );

  return (
    <section className="card" aria-labelledby="h">
      <h1 id="h">{t('connect.title', { the })}</h1>
      <p className="lede">{undo
        ? (wipes ? t('connect.undo.wipes') : t('connect.undo.keep'))
        : frame.recipe.fel.checkpoint ? t('connect.install.checkpoint')
        : frame.recipe.fel.writes ? t('connect.install.loader')
        : !canProveOriginal(frame) ? t('connect.install.neutral', { the })
        : t('connect.install')}</p>
      {!undo && s.releaseBeta && <p className="small">{t('release.beta')}</p>}
      {undo && s.undo.appsBack && (s.undo.removal
        ? <RemovalResult note={s.undo.removal} />
        : <Note tone="ok" title={frame.undo.giveBack.back} />)}
      {autoRecovery && (
        <Note tone="info" title={upperFirst(t('connect.undo.inRecovery', { the }))}>
          {rich(t, 'connect.undo.inRecoveryBody', { pick: <code>{frame.felPick}</code> })}
        </Note>
      )}
      {undo && !s.undo.appsBack && !s.undo.resetWaiting && s.undo.tried && (s.undo.skipped || !s.undo.appOutcome) && (
        <Note tone="info" title={s.undo.skipped ? t('connect.undo.skipped', { app: frame.app }) : t('connect.undo.notRemoved', { app: frame.app })}>
          {wipes ? t('connect.undo.resetRemoves', { app: frame.app }) : t('connect.undo.stillRestores', { app: frame.app, the })}
        </Note>
      )}
      {!autoRecovery && manualRecovery}
      {!undo && s.changed && <Note tone="info">{s.changed === 'unknown' ? t('connect.changed.unknown') : t('connect.changed.earlier')}</Note>}

      <div className={x.connectActs}>
        {needsAdbRestart ? (
          <button type="button" className="btn ember" disabled={!!s.busy || restartBusy} onClick={() => { void session.click('restart-loader', () => session.restartToLoader()); }}>
            {t('connect.adbLoader.button')}
          </button>
        ) : (
          <button type="button" className="btn ember" disabled={!!s.busy || restartBusy} onClick={() => { void session.click('connect', () => session.connectFel()); }}>
            {t('common.connect')}
          </button>
        )}
        <span className={x.askInline}>
          {needsAdbRestart
            ? rich(t, 'connect.adbLoader.ask', { pick: <code>{frame.asks.connect.pick}</code>, loader: <code>{frame.felPick}</code> })
            : rich(t, 'connect.ask', { pick: <code>{frame.felPick}</code> })}
        </span>
      </div>

      {/* Chrome on Windows leaves a device without a driver out of its list, so this can't wait until Connect found nothing.
          Below the button, which has no room to spare on a laptop, unless it's a step on the screen: above, or in the
          steps by hand below once they are open. Not where a serial port is picked first: WinUSB would take it away. */}
      {os === 'win' && !uart && (!winUsb || (autoRecovery && !manualOpen)) && <DriverNote os={os} line={frame.drivers.winHelp ?? frame.drivers.win} guide={frame.help.drivers} folded />}
      {os === 'linux' && <DriverNote os={os} line={frame.drivers.linux} guide={frame.help.drivers} folded />}

      {autoRecovery && (
        <Collapsible.Root open={manualOpen} onOpenChange={setManualOpen} className={x.manualFallback}>
          <Collapsible.Trigger className={x.quietLink} disabled={!!s.busy || restartBusy}>
            {t('connect.manualFallback.toggle')}
          </Collapsible.Trigger>
          <Collapsible.Content className={x.manualFallbackBox}>
            {manualRecovery}
          </Collapsible.Content>
        </Collapsible.Root>
      )}

      {(needsAdbRestart || (!autoRecovery && adbLoader && restarted) || (!undo && s.changed && s.changed !== 'unknown')) && (
        <div className="row">
          {needsAdbRestart && (
            <button type="button" className="btn ghost" disabled={!!s.busy || restartBusy} onClick={() => { void session.click('connect', () => session.connectFel()); }}>
              {t('connect.adbLoader.already')}
            </button>
          )}
          {!autoRecovery && adbLoader && restarted && (
            <button type="button" className="btn ghost" disabled={!!s.busy || restartBusy} onClick={() => { void session.click('restart-loader', () => session.restartToLoader()); }}>
              {t('connect.adbLoader.button')}
            </button>
          )}
          {!undo && s.changed && s.changed !== 'unknown' && (
            <button type="button" className="btn ghost" disabled={!!s.busy || restartBusy} onClick={() => { void session.click('undo', () => session.openUndo()); }}>
              {t('common.undoWithBackup')}
            </button>
          )}
        </div>
      )}

      {!undo && base && <InstalledAlready session={session} base={base} />}
      <LastRun />

      <div className={x.connectFoot}>
        <Foot keepOrder back={undo && (s.undo.appsBack || s.undo.resetWaiting) ? { run: () => { void session.click('undo', () => session.openUndo()); } } : undefined} busy={!!s.busy || restartBusy}>
          {!undo ? <Usually time={frame.time?.total} /> : <span />}
          <Dialog.Root>
            <Dialog.Trigger className={`btn ghost ${x.quietPhoto}`}>{t('connect.photo')}</Dialog.Trigger>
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
        </Foot>
        <div className={x.connectCredits}>
          <BuiltOn credits={stepCredits(frame.id, frame.credits, undo ? ['boot'] : undefined)} />
        </div>
      </div>
    </section>
  );
}

/** Full Uplight screen shown when ADB detects a different dedicated frame than the one selected. */
export function WrongFrameScreen({
  detected,
  expectedName,
  onSwitch,
  onDismiss,
  onHome,
}: {
  detected: DetectedFrame;
  expectedName: string;
  onSwitch: () => void;
  onDismiss: () => void;
  onHome: () => void;
}) {
  const t = useKilnT();
  const target = detected.hasGlassworks ? `${detected.route}/set-up` : detected.route;

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key.toLowerCase() !== 'escape') return;
      if (e.defaultPrevented) return;
      if (e.target instanceof Element && e.target.closest('[role="dialog"], [role="alertdialog"]')) return;
      if (document.querySelector('[role="dialog"], [role="alertdialog"]')) return;
      e.preventDefault();
      onDismiss();
    };
    document.addEventListener('keydown', onKey);
    return () => { document.removeEventListener('keydown', onKey); };
  }, [onDismiss]);

  return (
    <section className="card" aria-labelledby="h" role="alert">
      <p className={x.eyebrow}>
        <i className={`${x.dot} ${x.dotBad}`} aria-hidden="true" />
        {t('wrongFrame.title')}
      </p>
      <h1 id="h">{t('wrongFrame.heading', { name: detected.name })}</h1>
      <p className="lede">{t('wrongFrame.lede', { expected: expectedName })}</p>
      <div className={x.uCard}>
        <div className={x.uCardBody}>
          <b>{t('wrongFrame.detectedOverUsb')}</b>
          <small>{detected.name} · {detected.hasGlassworks ? t('wrongFrame.hasApp') : t('wrongFrame.hasInstaller')}</small>
        </div>
        <p className="small">{t('wrongFrame.switchNote')}</p>
      </div>
      <div className={x.connectActs}>
        <Link className="btn ember" href={target} onClick={onSwitch}>
          {t('wrongFrame.switch', { name: detected.name })}
        </Link>
        <button type="button" className="btn ghost" onClick={onDismiss}>
          {t('wrongFrame.tryAnother')}
        </button>
      </div>
      <div className={x.footRow}>
        <BackButton go={{ href: '/' }} onDone={onHome} label={t('wrongFrame.chooseAnother')} />
      </div>
    </section>
  );
}

/** A device came back that isn't the one set-up started on, or may not be. Nothing goes to it before the answer. */
export function SamePanelScreen({ ask, session, base }: { ask: 'other' | 'unsure'; session: StandardSession; base: string }) {
  const t = useKilnT();
  const again = () => { session.answerSamePanel('again'); };
  return (
    <section className="card" aria-labelledby="h" role="alert">
      <p className={x.eyebrow}><i className={`${x.dot} ${x.dotWarn}`} aria-hidden="true" />{t('wizard.yourTurn')}</p>
      <h1 id="h">{ask === 'other' ? t('samePanel.other.title') : t('samePanel.unsure.title')}</h1>
      <p className="lede">{ask === 'other' ? t('samePanel.other.body') : t('samePanel.unsure.body')}</p>
      <div className={x.connectActs}>
        {ask === 'other'
          ? <button type="button" className="btn ember" onClick={again}>{t('common.tryAgain')}</button>
          : <>
            <button type="button" className="btn ember" onClick={() => { session.answerSamePanel('same'); }}>{t('samePanel.same')}</button>
            <button type="button" className="btn ghost" onClick={again}>{t('samePanel.another')}</button>
          </>}
        {/* set-up from its first step, on a fresh page that knows nothing of the first panel: no Wi-Fi password, address, choice or backup of it goes along */}
        <button type="button" className="btn ghost" onClick={() => { registry.startOver(base); window.location.assign(withBase(`${base}${ROUTES['set-up']}`)); }}>{t('samePanel.new')}</button>
      </div>
    </section>
  );
}

/** Set-up stopped: nothing shows that the frame's own install ran on this device. The install from its start is the way on, or another device. */
export function NeedsInstallScreen({ s, session }: { s: WizardState; session: StandardSession }) {
  const t = useKilnT();
  // also what this tab did before a reload, and what may have begun
  const untouched = !s.wrote && !s.touched && !s.changed;
  return (
    <section className="card" aria-labelledby="h" role="alert">
      <p className={x.eyebrow}><i className={`${x.dot} ${x.dotWarn}`} aria-hidden="true" />{t('wizard.yourTurn')}</p>
      <h1 id="h">{t('needsInstall.title')}</h1>
      <p className="lede">{s.needsInstall?.app ? t('needsInstall.app') : t('needsInstall.body')} {t('needsInstall.backup')}</p>
      {untouched && <p className="small">{t('usb.undo.nothing')}</p>}
      <div className={x.connectActs}>
        <button type="button" className="btn ember" onClick={() => { void session.click('install', () => session.route('install')); }}>{t('needsInstall.go')}</button>
        <button type="button" className="btn ghost" onClick={() => { void session.click('route', () => session.anotherDevice()); }}>{t('wrongFrame.tryAnother')}</button>
      </div>
    </section>
  );
}

/** How long the browser's list may take to have the panel before the sheet offers help by itself. */
const UNSEEN_MS = 2 * 60_000;

const sentence = (s: string) => s.replace(/[^.!?)]$/, '$&.');

/** What helps a panel that keeps restarting: the frame's own way to more power first, then the cable it needs. */
const powerAdvice = (frame?: Partial<Pick<KilnFrame, 'power' | 'recoveryNote'>>) => frame?.power
  && { title: frame.power.title, body: [frame.power.body, ...(frame.recoveryNote?.scope === 'cable' ? [sentence(frame.recoveryNote.title)] : [])].join(' ') };

/**
 * What to do when the browser's list doesn't have the panel after an install. In this order: what the panel shows, time,
 * the cable and the power, another program. It never says to unplug the panel, and while a radio the frame agent writes by
 * itself may still be written (KilnFrame restoresControllerFirmwareOnRemoval), it says to leave it plugged in first.
 */
function Unseen({ app, frame }: { app: string; frame?: Partial<Pick<KilnFrame, 'power' | 'recoveryNote' | 'restoresControllerFirmwareOnRemoval'>> }) {
  const t = useKilnT();
  const [answer, setAnswer] = useState<StartupScreen>();
  const cable = frame?.recoveryNote?.scope === 'cable' ? frame.recoveryNote : undefined;
  const power = powerAdvice(frame);
  const radio = !!frame?.restoresControllerFirmwareOnRemoval;
  const steps = [
    <StartupQuestion key="see" answer={answer} choose={setAnswer} says={(a) => (a === 'starting' ? t('ask.unseen.starting', { app })
      : radio && a !== 'home' ? t(`ask.unseen.${a}.radio`) : t(`ask.unseen.${a}`))} />,
    <p key="wait"><b>{t(radio ? 'ask.unseen.wait.radio.title' : 'ask.unseen.wait.title')}</b> {t(radio ? 'ask.unseen.wait.radio' : 'ask.unseen.wait')}</p>,
    power
      ? <p key="cable"><b>{power.title}</b> {power.body} {t('ask.unseen.restarts')}</p>
      : <p key="cable">{radio && `${t('ask.unseen.after')} `}<b>{cable ? sentence(cable.title) : t('explain.tips.clean.cable.title')}</b> {cable ? cable.body : t('explain.tips.clean.cable.body')} {t('ask.unseen.power')}</p>,
    <p key="other"><b>{t('explain.tips.clean.otherProgram.title')}</b> {t('explain.tips.clean.otherProgram.body')}</p>,
  ];
  return (
    <ol className={`${x.stepList} ${x.unseen}`} aria-label={t('failure.whatToDo')}>
      {steps.map((step, i) => <li key={step.key}><span className={x.stepNum} aria-hidden="true">{i + 1}</span>{step}</li>)}
    </ol>
  );
}

/** The frame's words for its asks (KilnFrame `asks`): the pick after an install has no title of its own. */
type Asks = Partial<Record<AskKind, Omit<AskCopy, 'title'> & { title?: string }>>;

/** What the "your turn" sheet calls itself. The pick after an install isn't the end of it, whatever the frame's words say. */
export const askTitle = (t: T, kind: AskKind, asks: Asks, the: string) => (kind === 'adb' ? t('ask.unfinished.title', { the }) : asks[kind]?.title ?? '');

/** How high the strips at the top of the window are (layout.tsx: Gather's sharing, a beta's bar). They stay over an open sheet. */
function useTopBars() {
  const [height, setHeight] = useState(0);
  useEffect(() => {
    const bars = document.querySelector<HTMLElement>('.kiln-top-bars');
    if (!bars) return undefined;
    const size = new ResizeObserver(() => { setHeight(bars.offsetHeight); });
    size.observe(bars);
    return () => { size.disconnect(); };
  }, []);
  return height;
}

/**
 * 3 · Your turn: a sheet over the step when the browser needs a click. What to do is on the left; on the right, what the
 * browser's list looks like, or the help for a panel it doesn't have.
 */
export function YourTurn({ s, session, asks, the = 'the panel', frame, named = !!frame }: {
  s: WizardState; session: StandardSession; asks: Asks; the?: string; frame?: KilnFrame;
  /** `pick` is what the browser's list calls it, not only what people do (StandardFrame `listed`) */
  named?: boolean;
}) {
  const t = useKilnT();
  const st = useSetupT();
  const tx = useText();
  const ask = s.ask;
  const copy = ask && asks[ask.kind];
  const app = session.standard.app;
  // the help for a panel the list doesn't have: open once the person asks, an empty list, or two minutes
  const canHelp = !!frame && (ask?.kind === 'adb' || (ask?.kind === 'connect' && s.setup.phase === 'waiting' && !!s.setup.appNext));
  const [chosen, setChosen] = useState<boolean>();
  const [late, setLate] = useState(false);
  useEffect(() => {
    setChosen(undefined);
    setLate(false);
    if (!canHelp) return undefined;
    const timer = setTimeout(() => { setLate(true); }, UNSEEN_MS);
    return () => { clearTimeout(timer); };
  }, [canHelp]);
  const bars = useTopBars();
  const empty = !!ask?.notPicked;
  useEffect(() => { if (empty) setChosen(undefined); }, [empty]);
  const help = canHelp && (chosen ?? (late || empty));
  // before the app is on it, a panel whose own home screen is off already shows Android's "is starting", for as long as that takes
  const appNext = ask?.kind === 'adb' || (ask?.kind === 'connect' && s.setup.phase === 'waiting' && s.setup.appNext);
  const note = appNext && [t('ask.stillStarting', { the }), frame?.power?.before].filter(Boolean).join(' ');
  // the drawing of the browser's list, only with the one name the list has for it: a made-up one sends people looking
  const called = ask?.kind === 'reconnect' || ask?.kind === 'fastboot' ? frame?.pickNames?.[ask.kind] : undefined;
  const listed = !named || !copy ? undefined : called ?? (copy.pick.includes(' / ') ? undefined : copy.pick);
  return (
    <Dialog.Root open={!!ask}>
      <Dialog.Portal>
        <Dialog.Overlay className="overlay" />
        <Dialog.Content className={`sheet confirmation ${x.turnSheet} ${listed ? x.turnTwo : ''} ${canHelp ? x.turnTall : ''}`} style={{ '--bars': `${bars}px` } as CSSProperties} onEscapeKeyDown={(e) => { e.preventDefault(); if (ask?.kind === 'reconnect') session.asks.decline(); }} onPointerDownOutside={(e) => { e.preventDefault(); }}>
          {copy && (
            <Collapsible.Root open={help} onOpenChange={setChosen} className={x.turnCols}>
              {/* down to the button it's the same with and without the help: the button stays where it is */}
              <div className={x.turnNow}>
                <span className={x.turnEyebrow}><i className={`${x.dot} ${x.dotWarn} ${x.dotPulse}`} aria-hidden="true" />{t('wizard.yourTurn')}</span>
                <Dialog.Title asChild><h3>{askTitle(t, ask.kind, asks, the)}</h3></Dialog.Title>
                <Dialog.Description asChild>
                  <div className={x.turnText}>
                    {ask.kind === 'adb' && <p><b>{t('ask.unfinished.body', { app })}</b> {t('ask.waits', { the })}</p>}
                    <p>{copy.body}{ask.kind === 'fastboot' ? ` ${t('ask.modeChanged')}` : ''}</p>
                  </div>
                </Dialog.Description>
                <div className="confirm-pick"><span>{t('ask.pickDevice')}</span><code>{copy.pick}</code></div>
                {called && <p className="small">{frameRich(t('ask.called', { name: called }))}</p>}
                <button type="button" className="btn ember pulsing" disabled={ask.busy} aria-describedby={note && !help ? 'turn-note' : undefined} onClick={() => void session.asks.click()}>{upperFirst(t('ask.choose', { the }))}</button>
                {ask.busy && <p className="status work" role="status">{t('ask.selecting', { the })}</p>}
                {ask.error && <p className="status err" role="alert">{tx(ask.error)}{canHelp && ask.notPicked && <span className={x.turnSaid}> {t('ask.notListed')}</span>}</p>}
                {canHelp && (
                  <div className={x.unseenActs}>
                    <Collapsible.Trigger className={x.quietLink}>{t('ask.unseen.open')}</Collapsible.Trigger>
                    {help && ask.kind === 'adb' && !ask.busy && <button type="button" className={x.quietLink} onClick={() => session.asks.finishLater()}>{t('ask.later')}</button>}
                  </div>
                )}
                {/* below the button, so the help can take its place: it says the same and more */}
                {note && !help && <p id="turn-note" className={`small ${x.turnNote}`}>{note}</p>}
                {/* set-up's connect: after a reload with the device off, the person isn't stuck in the sheet. And a panel that reconnected */}
                {(ask.kind === 'reconnect' || (ask.kind === 'connect' && !ask.busy)) && session.asks.declinable() && <button type="button" className="link" onClick={() => session.asks.decline()}>{t('ask.notNow')}</button>}
              </div>
              {/* the other column: what comes next, and the help in its place. Without room for it, only the help, below */}
              {listed && !help && (
                <div className={x.turnPicture}>
                  <BrowserAsk listed={listed} short={the} the={the}>{st('kit.ask.body', { the })}</BrowserAsk>
                  {note && <p>{note}</p>}
                </div>
              )}
              {canHelp && <Collapsible.Content className={x.turnHelp}><Unseen app={app} frame={frame} /></Collapsible.Content>}
            </Collapsible.Root>
          )}
        </Dialog.Content>
      </Dialog.Portal>
    </Dialog.Root>
  );
}

/** `lines`: only the log's own lines, without the table of parts and their hashes (for a page people send a picture of). */
function TechLog({ s, lines = false }: { s: WizardState; lines?: boolean }) {
  const t = useKilnT();
  const [open, setOpen] = useState(false);
  return (
    <Collapsible.Root open={open} onOpenChange={setOpen} className="tech">
      <Collapsible.Trigger className="link">{open ? t('log.hide') : t('log.show')}</Collapsible.Trigger>
      <Collapsible.Content className="tech">
        {!lines && s.parts.length > 0 && (
          <div className="parts">
            {s.parts.map(([p, info]) => (
              <span key={p} style={{ display: 'contents' }}>
                <code>{p}</code>
                <span className="small">{info.size ? fmtSize(info.size) : ''}</span>
                <span className="h">{info.sha256 ?? (info.state === 'cur' && info.pct !== undefined ? `${Math.round(info.pct * 100)}%` : info.state === 'pend' ? '–' : '')}</span>
              </span>
            ))}
          </div>
        )}
        <pre className="rawlog">{[...s.log].reverse().join('\n') || t('log.empty')}</pre>
      </Collapsible.Content>
    </Collapsible.Root>
  );
}

/** What the page says for what Kiln hears: the one thing to do now, in big words, and what of the device has arrived. */
export function switchOnWords(t: T, heard: Heard, frame: Pick<KilnFrame, 'the' | 'short' | 'recovery'>) {
  const the = frame.the ?? `the ${frame.short}`;
  const label = frame.recovery.uart?.label ?? 'UART';
  switch (heard) {
    case 'nothing': return { title: t('connect.checking.uartTitle', { the }), todo: t('serial.nothing.do'), hears: t('serial.nothing.hears', { the }) };
    case 'unreadable': return { title: t('serial.unreadable.title', { the }), todo: t('serial.unreadable.do', { voltage: frame.recovery.uart?.voltage ?? 0 }), hears: t('serial.unreadable.hears') };
    case 'talking': return { title: t('serial.hears', { the }), todo: t('serial.talking.do'), hears: t('serial.hears', { the }) };
    case 'started': return { title: t('serial.again.title', { the }), todo: t('serial.started.do'), hears: t('serial.hears', { the }) };
    case 'passed': return { title: t('serial.passed.title'), todo: t('serial.passed.do', { label }), hears: t('serial.passed.hears', { the }) };
  }
}

/** How long nothing may come before the page says what to look at: enough to get to the switch, and for a start to be heard. */
const SILENT_S = 30;

/**
 * Kiln waits at the serial console for the person to switch the device on (kiln-core serial.ts): what to do now, and live
 * what it hears, for as long and as many starts as it takes.
 */
function SwitchOn({ s, heard, session, frame }: P & { heard: Heard }) {
  const t = useKilnT();
  const [now, setNow] = useState(Date.now);
  useEffect(() => {
    const tick = setInterval(() => { setNow(Date.now()); }, 1000);
    return () => { clearInterval(tick); };
  }, []);
  const sec = (now - s.progress.started) / 1000;
  const { title, todo, hears } = switchOnWords(t, heard, frame);
  const { uart } = frame.recovery;
  const note = frame.recoveryNote;
  const label = uart?.label ?? 'UART';
  const checks = heard === 'nothing' && sec >= SILENT_S ? [
    t('serial.check.wires', { label }),
    ...(uart?.adjacent ? [t('serial.check.header', { label, other: uart.adjacent.label })] : []),
    t('serial.check.port'),
  ] : [];
  return (
    <section className="card" aria-labelledby="h">
      <p className={x.eyebrow}>
        <i className={`${x.dot} ${heard === 'talking' ? '' : x.dotWarn} ${x.dotPulse}`} aria-hidden="true" />
        {heard === 'talking' ? t('connect.found.eyebrow') : t('wizard.yourTurn')}
      </p>
      <h1 id="h">{title}</h1>
      <p className={`lede ${x.switchOnDo}`}>{todo}</p>
      <div className={`${x.foundRow} ${x.hears}`}>
        <i className={x.foundSpin} aria-hidden="true" />
        <div className={x.foundCopy}>
          {hears !== title && <b>{hears}</b>}
          <small className={x.foundStepSub}>{t('serial.keeps')}</small>
        </div>
      </div>
      {checks.length > 0 && (
        <div role="group" aria-labelledby="check-h">
          <p id="check-h" className={x.checkTitle}>{t('serial.check.title')}</p>
          <ol className={x.stepList}>
            {checks.map((c, i) => <li key={c}><span className={x.stepNum} aria-hidden="true">{i + 1}</span><span>{c}</span></li>)}
          </ol>
        </div>
      )}
      {note && <Note {...noteLook(note)} title={note.title}>{note.body}</Note>}
      <div className={x.connectActs}>
        <button type="button" className="btn ghost" onClick={() => { session.stopWaiting(); }}>{t('connect.backToSteps')}</button>
      </div>
      <div className={x.foundFoot}>
        <span>{s.flow === 'install' && !s.changed ? t('connect.waiting.nothingWritten') : ''}</span>
        <TechLog s={s} />
      </div>
    </section>
  );
}

/** 4 · Install: the firing (plus the transient Checking / Found handoff right after Connect). */
export function Firing({ s, session, frame }: P) {
  const t = useKilnT();
  const tx = useText();
  const [now, setNow] = useState(() => s.progress.started);
  useEffect(() => {
    setNow(Date.now());
    const tick = setInterval(() => { setNow(Date.now()); }, 1000);
    return () => { clearInterval(tick); };
  }, []);
  const writesLoader = !!frame.recipe.fel.writes;
  const identifying = isIdentifying(s);
  const the = frame.the ?? `the ${frame.short}`;

  if (s.heard !== undefined) return <SwitchOn s={s} heard={s.heard} session={session} frame={frame} />;
  if (isFoundState(s, writesLoader)) {
    const chipConfirmed = !identifying;
    const uniqueChip = hasUniqueLoaderPick(frame.felPick);
    const stepText = chipConfirmed
      ? t('wizard.firing.start')
      : s.progress.title && s.progress.title !== t('wizard.progress.starting')
        ? tx(s.progress.title)
        : t('connect.checking.step');
    const stepSub = s.progress.sub ? tx(s.progress.sub) : '';
    const hasNextPrompt = Boolean(frame.asks.fastboot);
    const heading = !chipConfirmed
      ? t('connect.checking.title')
      : uniqueChip
        ? t('connect.found.title', { short: frame.short })
        : t('connect.connected.neutral');
    return (
      <section className="card" aria-labelledby="h">
        <p className={x.eyebrow}>
          <i className={x.dot} aria-hidden="true" />
          {t('connect.found.eyebrow')}
        </p>
        <h1 id="h">{heading}</h1>
        <p className="lede">{t('connect.found.lede')}</p>
        <div className={x.foundRow} role="status">
          <i className={x.foundSpin} aria-hidden="true" />
          <div className={x.foundCopy}>
            <span>{stepText}</span>
            {stepSub && <small className={x.foundStepSub}>{stepSub}</small>}
          </div>
        </div>
        <p className="small">{t('connect.found.keepPlugged')}</p>
        <div className={x.foundFoot}>
          <span>{hasNextPrompt ? t('connect.found.nextPrompt') : t('connect.found.auto')}</span>
          <TechLog s={s} />
        </div>
      </section>
    );
  }

  const steps = firingSteps(s, frame.short, writesLoader, canProveOriginal(frame));
  const at = steps.findIndex((m) => !m.done);
  const undo = s.flow === 'undo';
  const proveOrig = canProveOriginal(frame);
  const pct = Math.floor(s.progress.overall * 100);
  const end = s.progress.overall >= 0.996;
  const elapsedSec = s.progress.started ? Math.max(0, Math.floor((now - s.progress.started) / 1000)) : 0;
  // how long a step usually takes, where the frame's words say: the restart is the install's first boot
  const time = (m: (typeof steps)[number]) => (!undo && m.step ? frame.time?.steps?.[m.step] : undefined);
  const rows: ProgressRow[] = steps.map((m, i) => ({
    id: m.text,
    label: tx(m.text),
    state: m.done ? 'done' : i === at ? (s.ask ? 'turn' : 'now') : 'next',
    ...(time(m) ? { time: time(m) } : {}),
    ...(undo && i === at && s.progress.phase === 'boot' && s.progress.overall > 0.05 && s.progress.title ? { note: tx(s.progress.title) } : {}),
  }));
  const safety = firingSafetyNote(s, frame, t);
  const remainingText = s.ask ? '' : remainingTimeText(t, s, now);
  const showUndoChecking = safety.truth.undoVerifying;
  const undoHeading = end
    ? (proveOrig ? t('undo.restoring.done') : t('undo.restoring.done.neutral'))
    : (proveOrig ? t('undo.restoring.title') : t('undo.restoring.title.neutral'));

  return (
    <section className="card" aria-labelledby="h">
      <h1 id="h">{undo ? undoHeading : (end ? upperFirst(t('wizard.lock', { the })) : t('firing.keepPluggedIn'))}</h1>
      <p className="lede">
        {end
          ? (undo ? t('undo.restoring.restarting') : t('ask.unfinished.body', { app: frame.app }))
          : undo ? t('undo.restoring.lede') : t('firing.lede')}
      </p>

      <div className={x.nums}>
        <div className={x.bigPct} aria-hidden="true"><span>{pct}</span><i>%</i></div>
        <div className={x.clkCol}>
          <div className={x.clk} aria-hidden="true">
            <span>{clock(elapsedSec)}</span> <small>{t('firing.elapsed')}</small>
          </div>
          <span className={x.clkSub}>
            {remainingText
              ? remainingText
              : showUndoChecking
                ? t('firing.checkingParts')
                : !undo && frame.time?.total
                  ? <Usually time={frame.time.total} />
                  : ''}
          </span>
        </div>
      </div>

      <div className={x.firingProgress}>
        <Progress rows={rows} label={tx(s.progress.title)} overall={s.progress.overall} aside={s.ask ? undefined : tx(eta(s, now))} />
      </div>

      {/* what keeps the person safe while it writes (issue 672): derived from shared truth.ts */}
      <p className={x.safetyLine}>
        <i className={`${x.dot} ${safety.warn ? x.dotWarn : ''}`} aria-hidden="true" />
        <span>{safety.text}</span>
      </p>

      {!undo && safety.truth.hasFullBackup && s.backup && (
        <div className={x.step} role="group" aria-label={t('firing.savedBackup')}>
          <BackupDownload backup={describeBackup(s.backup)} session={session} proveOriginal={safety.truth.canProveOriginal} />
        </div>
      )}

      <BuiltOn credits={stepCredits(frame.id, frame.credits, undo ? ['boot'] : undefined)} />

      <div className={x.firingFoot}>
        <span>{end ? '' : t('firing.darkScreen')}</span>
        <TechLog s={s} />
      </div>
    </section>
  );
}

const zones = () => (Intl as { supportedValuesOf?: (k: string) => string[] }).supportedValuesOf?.('timeZone') ?? [];
const LOCALES = ['en-US', 'en-GB', 'en-AU', 'en-CA', 'de-DE', 'fr-FR', 'fr-CA', 'es-ES', 'es-US', 'es-MX', 'it-IT', 'nl-NL', 'pt-PT', 'pt-BR',
  'pl-PL', 'cs-CZ', 'sv-SE', 'da-DK', 'nb-NO', 'fi-FI', 'ru-RU', 'uk-UA', 'tr-TR', 'el-GR', 'hu-HU', 'ro-RO', 'ja-JP', 'ko-KR', 'zh-CN', 'zh-TW', 'zh-HK'];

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
  const rows = setup.apply ? ROWS.filter((r) => r.id === 'prefs')
    : ROWS.filter((r, i) => r.id !== 'keyboard' || reached.has('keyboard') || (setup.chosen?.keyboard !== false && i > cur));
  const at = rows.findIndex((r) => r.id === ROWS[cur]?.id);
  const { sub, note } = now ? nowSays(t, now, setup.update) : {};
  const says = [rows[at]?.text(t, frame.app), sub, note].filter(Boolean).join('. ').replace(/\.\./g, '.');
  return (
    <section className="card" aria-labelledby="h">
      <h1 id="h">{setup.apply ? t('app.settings.title') : setup.update ? t('app.updating', { app: frame.app }) : t('app.installing', { app: frame.app })}</h1>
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
  const [clockMode, setClockMode] = useState(was ? (was.clock24 ? '24' : '12') : new Intl.DateTimeFormat(here, { hour: 'numeric' }).resolvedOptions().hour12 ? '12' : '24');
  const offersKeyboard = frame.touch && frame.offersKeyboard !== false;
  const [keyboard, setKeyboard] = useState(offersKeyboard && (was?.keyboard ?? true));
  const busy = !!setup.installing;
  useEffect(() => {
    session.keepSettings({ locale: locale || undefined, timezone: tz || undefined, clock24: clockMode === '24', keyboard });
  }, [session, locale, tz, clockMode, keyboard]);
  if (setup.installing) return <Installing frame={frame} setup={setup} />;
  return (
    <section className="card" aria-labelledby="h">
      <h1 id="h">{setup.update && !setup.apply ? t('app.update.title', { app: frame.app }) : t('app.settings.title')}</h1>
      <p className="lede">{setup.update && !setup.apply ? t('app.update.lede') : t('app.settings.lede')}</p>
      <div className={x.uCard}>
        <div className="fields">
          <label className="field"><span>{t('app.settings.language')}</span>
            <select className="select" value={locale} onChange={(e) => { setLocale(e.target.value); }} disabled={busy}>
              <option value="">{t('app.settings.leave')}</option>
              {locales.map(({ tag, n }) => <option key={tag} value={tag}>{n} ({tag})</option>)}
            </select>
          </label>
          <label className="field"><span>{t('app.settings.timeZone')}</span>
            <select className="select" value={tz} onChange={(e) => { setTz(e.target.value); }} disabled={busy}>
              <option value="">{t('app.settings.leave')}</option>
              {tzs.map((z) => <option key={z} value={z}>{z.replace(/_/g, ' ')}</option>)}
            </select>
          </label>
        </div>
        <div className="spread">
          <RadioGroup.Root className="seg" value={clockMode} onValueChange={setClockMode} aria-label={t('app.settings.clock')} disabled={busy}>
            <RadioGroup.Item value="12">{t('app.settings.12h')}</RadioGroup.Item>
            <RadioGroup.Item value="24">{t('app.settings.24h')}</RadioGroup.Item>
          </RadioGroup.Root>
          {offersKeyboard && !setup.apply && <label className="check"><input type="checkbox" checked={keyboard} onChange={(e) => { setKeyboard(e.target.checked); }} disabled={busy} /> {t('app.settings.keyboard')}</label>}
        </div>
      </div>
      {setup.error && <p className="status err" role="alert">{tx(setup.error)}</p>}
      <Foot>
        {setup.apply ? <span /> : <span className="small">{t('app.settings.takes')}</span>}
        <button type="button" className="btn ember" disabled={busy || !!s.busy}
          onClick={() => { void session.click('install-app', () => session.installApp({ locale: locale || undefined, timezone: tz || undefined, clock24: clockMode === '24', keyboard })); }}>
          {setup.apply ? t('common.continue') : setup.update ? t('app.update.go') : t('app.install', { app: frame.app })}
        </button>
      </Foot>
    </section>
  );
}

/** `ask`: what the person picks next in the browser's list. Nothing runs out meanwhile, so no clock runs either. */
export function Waiting({ setup, ask, the = 'the panel', power }: { setup: Extract<Setup, { phase: 'waiting' }>; ask?: AskKind; the?: string; /** the frame's line on power, for its first start */ power?: string }) {
  const t = useKilnT();
  const tx = useText();
  if (ask) {
    return (
      <section className="card" aria-labelledby="h">
        <h1 id="h">{t('waiting.pick', { the })}</h1>
        <p className="lede">{ask === 'adb' ? `${t('explain.said.installed')} ` : ''}{t('ask.waits', { the })}</p>
      </section>
    );
  }
  const connecting = /^Connecting\b/.test(setup.note);
  return (
    <section className="card" aria-labelledby="h">
      <h1 id="h">{connecting ? t('waiting.connecting') : t('waiting.starting')}</h1>
      <Wait what={tx(setup.note)} typical={setup.typical} note={t('waiting.note')} />
      {!connecting && power && <p className="small">{power}</p>}
    </section>
  );
}

/** The rest left for later (the sheet's Finish later): what is still to do, and the way back to it. Nothing runs. */
function Later({ s, session, frame, setup, base, radio }: SP & { setup: Extract<Setup, { phase: 'later' }>; base?: string; radio?: boolean }) {
  const t = useKilnT();
  const path = `${base ?? ''}${ROUTES['set-up']}`;
  const [at, setAt] = useState(path);
  useEffect(() => { setAt(`${window.location.host}${withBase(path)}`); }, [path]);
  const go = () => { void session.click('resume', () => session.route('resume')); };
  const wait = !!setup.ending || !!s.busy;
  const steps = [
    ...(radio ? [t('later.radio')] : []),
    // it is this very page: the link is there to copy or to keep, and a click on it goes on like the button
    rich(t, 'later.open', { link: <a className="link" href={path} onClick={(e) => { if (e.metaKey || e.ctrlKey || e.shiftKey) return; e.preventDefault(); if (!wait) go(); }}>{at}</a> }),
    ...(radio ? [] : [frame.connect.body]), // it stays plugged in there
    setup.written ? rich(t, 'later.pick', { pick: <code>{frame.connect.pick}</code> }, { app: frame.app }) : rich(t, 'later.pickOnly', { pick: <code>{frame.connect.pick}</code> }),
  ];
  return (
    <section className="card" aria-labelledby="h">
      <h1 id="h">{t('later.title')}</h1>
      <p className="lede">{setup.written ? `${t('explain.said.installed')} ${t('ask.unfinished.body', { app: frame.app })}` : t('later.lede')}</p>
      <ol className={x.stepList} aria-label={t('failure.whatToDo')}>
        {steps.map((step, i) => <li key={i}><span className={x.stepNum} aria-hidden="true">{i + 1}</span><span>{step}</span></li>)}
      </ol>
      <Foot back={null}>
        <button type="button" className="btn ember" disabled={wait} onClick={go}>{t('picker.finishSetUp')}</button>
        {setup.ending && <p className="small" role="status">{t('later.ending')}</p>}
      </Foot>
    </section>
  );
}

/** For someone who comes back to a panel that is installed already: the way to its set-up, before the steps into recovery mode. */
function InstalledAlready({ session, base }: { session: StandardSession; base: string }) {
  const t = useKilnT();
  const search = session.simulated && typeof location !== 'undefined' ? location.search : '';
  return <p className="small">{rich(t, 'connect.installedAlready', { finish: <Link className="link" href={`${base}${ROUTES['set-up']}${search}`}>{t('picker.finishSetUp')}</Link> })}</p>;
}

/** A pane's icon from the pane catalog (packages/frame-card: each pane's icon.svg). */
const paneIcon = (id: string) => paneById(id)?.icon;

/** The set-up step, one phase at a time. */
export function SetUp(p: SP & { base?: string; power?: string; radio?: boolean }) {
  const setup = p.s.setup;
  switch (setup.phase) {
    case 'later': return <Later {...p} setup={setup} />;
    case 'waiting': return <Waiting setup={setup} ask={p.s.ask?.kind} the={p.frame.the} power={p.power} />;
    case 'settings': return <Settings {...p} setup={setup} />;
    case 'wifi': return <Wifi busy={!!p.s.busy} steps={p.session} setup={setup} />;
    case 'ha': return <HomeAssistant key={`ha ${p.session.fresh}`} busy={!!p.s.busy} steps={p.session} setup={setup} />;
    case 'shards': return <Shards busy={!!p.s.busy} steps={p.session} setup={setup} />;
    case 'panes': return <Panes key={`panes ${p.session.fresh}`} busy={!!p.s.busy} steps={p.session} setup={setup} icons={paneIcon} />;
    case 'radio': return <Radio key={`${setup.radio.mode} ${p.session.fresh}`} busy={!!p.s.busy} steps={p.session} setup={setup} />;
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

function BackupDownload({ backup, session, proveOriginal = true }: {
  backup: NonNullable<DoneState['backup']>;
  session: StandardSession;
  proveOriginal?: boolean;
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
        <div className={x.file}>
          <strong>{backup.name}</strong>
          <span id="backup-info">{tx(backup.info)}</span>
          {!backup.diagnostic && (
            <span className={x.statusDotRow}>
              <i className={x.dot} aria-hidden="true" />
              {t('done.backup.inBrowser')}
            </span>
          )}
        </div>
        <button type="button" className="btn ghost" disabled={preparing} aria-describedby="backup-info" onClick={() => { void saveBackup(); }}>
          {preparing ? t('backup.preparing') : backup.diagnostic ? t('backup.downloadDiagnostic') : t('backup.download')}
        </button>
      </div>
      <p className="small">{backupHint(backup, proveOriginal, t, tx)}</p>
      {error && <p role="alert" className="status err">{backup.diagnostic ? t('backup.failedDiagnostic') : t('backup.failed')}</p>}
      {preview && <p role="status" className="small">{t('backup.demo')}</p>}
      {backup.error && <p className="status err" role="alert">{tx(backup.error)}</p>}
    </>
  );
}

/**
 * What Undo keeps of the app storage it erases (BackupPlan.erasesStorage): that it does, before it starts (`ahead`), and
 * a copy that is in this browser now, with its Delete. Deleting it never touches a backup.
 */
export function StorageCopy({ session, ahead = false }: { session: Session; ahead?: boolean }) {
  const t = useKilnT();
  const { lang } = useLanguage();
  const [copies, setCopies] = useState<BackupMeta[]>([]);
  const [state, setState] = useState<'idle' | 'deleting' | 'deleted' | 'failed'>('idle');
  useEffect(() => {
    let on = true;
    session.storageCopies().then((c) => { if (on) setCopies(c); }, () => {}); // storage that can't be read shows no copy
    return () => { on = false; };
  }, [session]);
  const remove = () => {
    setState('deleting');
    session.deleteStorageCopies(copies).then(() => { setState('deleted'); }, () => { setState('failed'); });
  };
  const oldest = copies.at(-1);
  if (!ahead && !oldest) return null;
  const many = copies.length > 1;
  const facts = oldest && { size: fmtSize(oldest.files[0]?.size ?? 0), date: formatBackupDate(oldest, lang) ?? oldest.id };
  return (
    <>
      {ahead && <p className="small">{t('undo.copy.ahead')}</p>}
      {facts && state !== 'deleted' && (
        <Note tone="info" title={many ? t('undo.copy.titleMany') : t('undo.copy.title')}>
          {many ? t('undo.copy.keptMany', { count: copies.length, ...facts }) : t('undo.copy.kept', facts)}
          <div className={x.undoNoteAct}>
            <button type="button" className="btn ghost" disabled={state === 'deleting'} onClick={remove}>{many ? t('undo.copy.deleteMany') : t('undo.copy.delete')}</button>
          </div>
        </Note>
      )}
      <p className="small" role="status">
        {state === 'deleted' ? (many ? t('undo.copy.deletedMany') : t('undo.copy.deleted')) : state === 'failed' ? t('undo.copy.failed') : ''}
      </p>
    </>
  );
}

/**
 * 7 · Done: calm Uplight completion with cool sky-to-violet light on the panel stage. After an install it is the list of
 * what is left (Installed.tsx); after Undo, what is back.
 */
export function Done({ s, session, frame, children, home, proveOriginal = true, radioSkipped }: SP & {
  home?: HomeActions;
  children?: ReactNode;
  proveOriginal?: boolean;
  radioSkipped?: KilnFrame['undo']['controllerSkipped'];
}) {
  const t = useKilnT();
  const tx = useText();
  const d = s.done!;
  if (s.flow === 'install') return <Installed s={s} session={session} frame={frame} home={home} proveOriginal={proveOriginal}>{children}</Installed>;
  return (
    <section className="card" aria-labelledby="h">
      <p className={x.eyebrow}>
        <i className={x.dot} aria-hidden="true" />
        {t('undo.done.eyebrow')}
      </p>
      <h1 id="h">{doneTitle(d, proveOriginal, t, tx)}</h1>
      {d.body && <p className="lede">{tx(d.body)}</p>}
      {d.removal && <RemovalResult note={d.removal} />}
      {d.radioWarning && (
        <>
          <p className="small">{radioSkipped?.verified ?? t('undo.done.bootVerified')}</p>
          <Note tone="turn" title={d.radioWarning === 'skipped' ? t('undo.done.radioSkipped') : t('undo.done.radioUnconfirmed')}>{radioSkipped?.next ?? t('undo.done.radioNext')}</Note>
        </>
      )}
      {!d.radioWarning && (
        <div className={x.uCard}>
          <div className={x.uCardBody}>
            <b>{t('undo.done.verifiedTitle')}</b>
            <p className="small">{t('undo.done.verifiedBody')}</p>
          </div>
        </div>
      )}
      {!!d.left?.length && (
        <Note tone="info">
          {d.left.some((l) => l.what === 'network-check') && <span>{t('undo.done.leftNetworkCheck')} </span>}
          {d.left.some((l) => l.what === 'adb-key-timeout') && <span>{t('undo.done.leftKeyTimeout')}</span>}
        </Note>
      )}
      {d.launcherOff && (
        <Note tone="info" title={t('undo.done.launcherOff', { maker: d.launcherOff })}>
          {t('undo.done.launcherOffBody', { maker: d.launcherOff, app: frame.app })}
        </Note>
      )}
      {children}
      <div className={x.undoActs}>
        <Link className="btn ember" href="/">{t('done.backToKiln')}</Link>
        <button type="button" className={x.quietLink} onClick={() => { void session.route('install'); }}>
          {t('undo.done.installAgain')}
        </button>
      </div>
      {d.showLog && <TechLog s={s} lines />}
    </section>
  );
}

/** Formats a saved backup's date and time in the page's language, or undefined if none can be parsed. */
function formatBackupDate(meta: { id: string; created: string }, lang: string): string | undefined {
  const d = parseBackupDate(meta);
  if (!d) return undefined;
  try {
    return new Intl.DateTimeFormat(lang, { dateStyle: 'medium', timeStyle: 'short' }).format(d);
  } catch {
    return d.toISOString().slice(0, 16).replace('T', ' ');
  }
}

/**
 * 8a · Undo step 1 (Backup): choose how to restore and confirm which backup to use. Nothing touches the panel yet;
 * Continue checks the backup and moves to Remove Glassworks (or straight to Recovery if that step is already done).
 */
export function Undo({ s, session, frame }: P) {
  const t = useKilnT();
  const tx = useText();
  const { lang } = useLanguage();
  const u = s.undo;
  const file = useRef<HTMLInputElement>(null);
  const [cliOpen, setCliOpen] = useState(false);
  const depths = undoDepths(frame);
  const depth = undoDepth(u, frame);
  const the = frame.the ?? `the ${frame.short}`;
  const uTruth = undoTruth(s, frame);
  const busy = !!s.busy;
  const checkingBrowser = Boolean((u.checking && u.source !== 'file') || u.checkingId);
  const fileDisabled = Boolean((u.source === 'file' && u.checking) || busy);
  const browserBackups = u.browserBackups ?? [];
  const showPicker = (u.source === 'browser' && browserBackups.length > 1)
    || (!u.source && browserBackups.length > 0 && (browserBackups.length > 1 || browserBackups.some((o) => o.problem)));
  const pickedNewest = Boolean(
    u.autoPicked && !checkingBrowser && u.source === 'browser' && u.selectedId === browserBackups[0]?.id && !u.fallbackNote,
  );
  const hasBrowser = Boolean(u.hasBrowserBackups || u.inBrowser);
  const selectedDate = u.selectedId ? formatBackupDate({ id: u.selectedId, created: u.selectedDate ?? '' }, lang) : undefined;
  const fileBtnLabel = u.source === 'file'
    ? t('undo.backup.another')
    : u.source === 'browser' && uTruth.usable
      ? t('undo.backup.useFile')
      : t('undo.backup.choose');
  const chooseFileBtn = (
    <button
      type="button"
      className={uTruth.primaryAction === 'choose-file' ? 'btn ember' : 'btn ghost'}
      disabled={fileDisabled}
      onClick={() => { file.current?.click(); }}
    >
      {fileBtnLabel}
    </button>
  );
  const eyebrowText = uTruth.eyebrow === 'apps-done'
    ? t('undo.eyebrow.locked')
    : uTruth.eyebrow === 'changed'
      ? t('undo.eyebrow.changed')
      : t('undo.eyebrow.clean');
  const ledeText = uTruth.panelAlreadyChanged
    ? (depths.length > 1 ? t('undo.lede.changed') : frame.undo[depth].detail)
    : depths.length > 1
      ? (uTruth.usable || checkingBrowser ? t('undo.lede', { the }) : t('undo.lede.noBackup', { the }))
      : t('undo.ledeOne', { detail: frame.undo[depth].detail, the });

  return (
    <section className="card" aria-labelledby="h">
      <p className={x.eyebrow}>{eyebrowText}</p>
      <h1 id="h">{uTruth.canProveOriginal ? t('undo.title') : t('undo.title.neutral')}</h1>
      <p className="lede">{ledeText}</p>
      {s.changed && (
        <Note tone="info">{s.changed === 'unknown' ? t('connect.changed.unknown') : t('connect.changed.earlier')}</Note>
      )}
      {depths.length > 1 && (
        <RadioGroup.Root className="list" value={depth} onValueChange={(v) => { session.store.dispatch({ type: 'undo', patch: { depth: v as UndoDepth } }); }} aria-label={t('undo.option')}>
          {depths.map((d) => (
            <RadioGroup.Item key={d} value={d} className="opt">
              <span className="rd" />
              <span className="t"><span>{frame.undo[d].title}</span><small>{frame.undo[d].detail}</small></span>
            </RadioGroup.Item>
          ))}
        </RadioGroup.Root>
      )}

      {showPicker ? (
        <div className={x.undoBackupSection}>
          <div className={x.undoBackupHeader}>
            <div className={x.undoBackupInfo}>
              <span className={x.undoBackupHead}>
                <i className={`${x.dot} ${checkingBrowser ? `${x.dotWarn} ${x.dotPulse}` : (uTruth.refused || !u.source ? x.dotBad : '')}`} aria-hidden="true" />
                <b>{browserBackups.length > 1 ? t('undo.backup.browserMany') : t('undo.backup.browser')}</b>
              </span>
              {(u.source === 'browser' || checkingBrowser) && (
                <span className="small">
                  {pickedNewest ? t('undo.backup.pickHint') : t('undo.backup.pickHintOther')}
                  {frame.recipe.backup.preferEarlier && ` ${t('undo.backup.pickHintRetry')}`}
                </span>
              )}
            </div>
            {chooseFileBtn}
          </div>
          {u.fallbackNote && (
            <Note tone="info">{tx(u.fallbackNote)}</Note>
          )}
          <RadioGroup.Root
            className="list"
            value={u.checkingId ?? u.selectedId ?? ''}
            onValueChange={(id) => { void session.undoSelectBrowser(id); }}
            aria-label={t('undo.backup.pickLabel')}
          >
            {browserBackups.map((opt) => {
              const dateLabel = formatBackupDate(opt, lang);
              const metaLine = tx(t('undo.file.inBrowser', { id: opt.id, count: opt.fileCount }));
              const isCheckingRow = u.checkingId === opt.id;
              const permanentlyDisabled = opt.problem === 'damaged' || opt.problem === 'refused';
              const disabled = permanentlyDisabled || busy;
              return (
                <RadioGroup.Item
                  key={opt.id}
                  value={opt.id}
                  disabled={disabled}
                  aria-busy={isCheckingRow || undefined}
                  className={`opt ${permanentlyDisabled ? x.undoBackupDisabled : ''}`}
                >
                  <span className="rd" />
                  <span className="t">
                    <span className={x.undoBackupOptHead}>
                      <span>{dateLabel ?? opt.id}</span>
                      {isCheckingRow ? (
                        <span className={x.undoBackupBadgeWarn}>{t('undo.backup.checkingRow')}</span>
                      ) : opt.problem === 'unreadable' ? (
                        <span className={x.undoBackupBadgeWarn}>{t('undo.backup.unreadable')}</span>
                      ) : opt.problem ? (
                        <span className={x.undoBackupBadge}>
                          {opt.problem === 'damaged' ? t('undo.backup.damaged') : t('undo.backup.unusable')}
                        </span>
                      ) : null}
                    </span>
                    {opt.problem === 'damaged' ? (
                      <small>{t('undo.backup.damagedDetail')}</small>
                    ) : opt.problem === 'unreadable' ? (
                      <small>{t('undo.backup.unreadableDetail')}</small>
                    ) : opt.firmware ? (
                      <small>{t('undo.backup.firmware', { version: opt.firmware })}</small>
                    ) : null}
                    <small className={x.undoBackupId}>{metaLine}</small>
                  </span>
                </RadioGroup.Item>
              );
            })}
          </RadioGroup.Root>
        </div>
      ) : u.source === 'browser' && u.inBrowser ? (
        <div className={x.undoBackupCard}>
          <div className={x.undoBackupInfo}>
            <span className={x.undoBackupHead}>
              <i className={`${x.dot} ${uTruth.refused ? x.dotBad : ''}`} aria-hidden="true" />
              <b>{t('undo.backup.browser')}</b>
            </span>
            {(selectedDate || u.selectedFirmware) && (
              <span className={x.undoBackupMeta}>
                {selectedDate}
                {selectedDate && u.selectedFirmware ? ' · ' : ''}
                {u.selectedFirmware ? t('undo.backup.firmware', { version: u.selectedFirmware }) : ''}
              </span>
            )}
            <span className="small">{tx(u.inBrowser)}</span>
          </div>
          {chooseFileBtn}
        </div>
      ) : u.source === 'file' && u.ready && u.file ? (
        <div className={x.undoBackupCard}>
          <div className={x.undoBackupInfo}>
            <span className={x.undoBackupHead}>
              <i className={`${x.dot} ${uTruth.refused ? x.dotBad : ''}`} aria-hidden="true" />
              <b>{t('undo.backup.file')}</b>
            </span>
            <span className="small">{tx(u.file)}</span>
          </div>
          <span className={x.undoBackupBtns}>
            {hasBrowser && (
              <button type="button" className="btn ghost" disabled={fileDisabled} onClick={() => { void session.undoFromBrowser(); }}>
                {t('undo.backup.useBrowser')}
              </button>
            )}
            {chooseFileBtn}
          </span>
        </div>
      ) : u.checking ? (
        <div className={x.undoBackupCard}>
          <div className={x.undoBackupInfo}>
            <span className={x.undoBackupHead}>
              <i className={`${x.dot} ${x.dotWarn} ${x.dotPulse}`} aria-hidden="true" />
              <b>{u.source === 'file' ? t('undo.backup.checking') : t('undo.backup.checkingBrowser')}</b>
            </span>
            <span className="small">{u.source === 'file' ? tx(u.file) : t('undo.backup.checkingBrowserSub')}</span>
          </div>
          <span className={x.undoBackupBtns}>
            {u.source === 'file' && hasBrowser && (
              <button type="button" className="btn ghost" disabled onClick={() => { void session.undoFromBrowser(); }}>
                {t('undo.backup.useBrowser')}
              </button>
            )}
            {chooseFileBtn}
          </span>
        </div>
      ) : uTruth.badFile ? (
        <div className={x.undoBackupCard}>
          <div className={x.undoBackupInfo}>
            <span className={x.undoBackupHead}>
              <i className={`${x.dot} ${x.dotBad}`} aria-hidden="true" />
              <b>{t('undo.backup.badFile')}</b>
            </span>
            <span className="small">{frameRich(tx(u.file) ?? '')}</span>
          </div>
          <span className={x.undoBackupBtns}>
            {hasBrowser && (
              <button type="button" className="btn ghost" disabled={fileDisabled} onClick={() => { void session.undoFromBrowser(); }}>
                {t('undo.backup.useBrowser')}
              </button>
            )}
            {chooseFileBtn}
          </span>
        </div>
      ) : !u.note ? (
        <div className={x.undoBackupCard}>
          <div className={x.undoBackupInfo}>
            <span className={x.undoBackupHead}>
              <i className={`${x.dot} ${x.dotWarn}`} aria-hidden="true" />
              <b>{t('undo.backup.none.title')}</b>
            </span>
            <span className="small">{t('undo.backup.none.body')}</span>
            <span className={`small ${x.undoBackupHint}`}>{frameRich(t('undo.backup.fileHint', { prefix: frame.recipe.backup.idPrefix }))}</span>
          </div>
          {chooseFileBtn}
        </div>
      ) : null}

      {u.note && (
        <Note tone={uTruth.refused ? 'bad' : u.note.kind === 'ok' ? 'ok' : 'info'} title={tx(u.note.title)}>
          {frameRich(tx(u.note.sub))}
          {u.note.link && <>{' '}<a className="link" href={u.note.link.href} target="_blank" rel="noopener">{tx(u.note.link.text)}</a></>}
          {uTruth.fileButtonInNote && (
            <>
              <div className={x.undoNoteHint}>{frameRich(t('undo.backup.fileHint', { prefix: frame.recipe.backup.idPrefix }))}</div>
              <div className={x.undoNoteAct}>
                {chooseFileBtn}
                {uTruth.unreadable && hasBrowser && (
                  <button type="button" className="btn ghost" disabled={busy} onClick={() => { void session.undoFromBrowser(); }}>
                    {t('common.tryAgain')}
                  </button>
                )}
              </div>
            </>
          )}
        </Note>
      )}

      {frame.recipe.backup.erasesStorage && <StorageCopy session={session} ahead />}

      <input ref={file} type="file" accept=".zip" hidden onChange={(e) => { const f = e.target.files?.[0]; if (f) void session.undoFromFile(f); }} />

      <div className={x.undoActs}>
        <button
          type="button"
          className={uTruth.primaryAction === 'continue' ? 'btn ember' : 'btn ghost'}
          disabled={!uTruth.usable || busy}
          aria-describedby={!uTruth.usable ? 'undo-continue-hint' : undefined}
          onClick={() => { void session.click('undo-continue', () => session.undoContinue()); }}
        >
          {t('common.continue')}
        </button>
        {u.source === 'browser' && uTruth.usable && (
          <button type="button" className={x.quietLink} onClick={() => { session.downloadUndoBackup(); }}>
            {t('undo.backup.download')}
          </button>
        )}
        {!uTruth.usable && !checkingBrowser && (
          <span id="undo-continue-hint" className={x.undoContinueHint}>{t('undo.continueHint')}</span>
        )}
      </div>

      <Collapsible.Root open={cliOpen} onOpenChange={setCliOpen}>
        <div className={`${x.footRow} ${x.undoFootRow}`}>
          <BackButton go={{ href: '/' }} />
          <span className={x.footSpacer} />
          {frame.help.undoCli && <Collapsible.Trigger className={x.quietLink}>{t('undo.cli.toggle')}</Collapsible.Trigger>}
        </div>
        <Collapsible.Content className={x.undoCliBox}>
          <p className="small">{rich(t, 'undo.cli', { cli: <code>{frame.help.undoCli}</code> })}</p>
        </Collapsible.Content>
      </Collapsible.Root>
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
  const { lang } = useLanguage();
  const u = s.undo;
  const depth = undoDepth(u, frame);
  const words = frame.undo.giveBack;
  const the = frame.the ?? `the ${frame.short}`;
  const wipes = depth === 'factory' && !!frame.wayBack?.wipe;
  const held = undoRadioHeld(u);
  const canSkip = undoCanSkipRemove(u, frame);
  const canFactory = undoCanFactoryReset(frame) && !held;
  // the ways on come back by themselves when the time is up
  const [, lapsed] = useReducer((n: number) => n + 1, 0);
  const until = u.radioHold?.until;
  useEffect(() => {
    if (!until || until <= Date.now()) return undefined;
    const timer = setTimeout(lapsed, until - Date.now() + 50);
    return () => { clearTimeout(timer); };
  }, [until]);
  const giving = u.note?.kind === 'busy';
  const canGoOn = undoGivenBack(u, frame);
  const stopped = !giving && !canGoOn && u.note?.kind === 'err';
  const interruptedHint = Boolean(u.interruptedHint && !held && !canGoOn && !u.firmwareMismatch && (!stopped || !u.giveBackStarted));
  const [fwAnywayOpen, setFwAnywayOpen] = useState(false);
  useEffect(() => { if (!u.firmwareMismatch) setFwAnywayOpen(false); }, [u.firmwareMismatch]);
  // Named by its date in the page's language, which the session's text can't know.
  const fits = u.note?.fits ? u.browserBackups?.find((b) => b.id === u.note?.fits) : undefined;
  const fitsFrom = fits && formatBackupDate(fits, lang);
  if (giving) {
    return (
      <section className="card" aria-labelledby="h">
        <p className={x.eyebrow}>
          <i className={`${x.dot} ${x.dotWarn} ${x.dotPulse}`} aria-hidden="true" />
          {t('undo.remove.eyebrow')}
        </p>
        <h1 id="h">{words.giving}</h1>
        <Wait what={tx(u.note?.sub || words.giving)} note={t('undo.remove.keep', { the })} />
      </section>
    );
  }
  const skipLabel = wipes
    ? t('undo.remove.skipButton')
    : stopped && u.tried
      ? t('undo.remove.bootOnly')
      : t('undo.remove.bootOnlyStart');
  const busy = Boolean(s.busy || u.checking || u.checkingId);

  return (
    <section className="card" aria-labelledby="h">
      <p className={x.eyebrow}>{t('undo.remove.eyebrow')}</p>
      <h1 id="h">{t('undo.remove.title', { app: frame.app })}</h1>
      <p className="lede">{canGoOn ? t('undo.remove.canGoOn') : words.lede}</p>
      {interruptedHint && (
        <Note tone="info" title={t('undo.remove.interruptedTitle')}>
          {t('undo.remove.interruptedBody', { app: frame.app })}
        </Note>
      )}
      {u.note && (
        <Note tone={canGoOn ? 'turn' : u.note.kind === 'err' ? 'bad' : 'info'} title={tx(u.note.title)}>
          {fitsFrom ? t('undo.fwMismatch.kernelMatchBody', { date: fitsFrom }) : tx(u.note.sub)}
          {u.note.link && <>{' '}<a className="link" href={u.note.link.href} target="_blank" rel="noopener">{tx(u.note.link.text)}</a></>}
        </Note>
      )}
      {!canGoOn && !interruptedHint && !(stopped && u.tried) && (!u.firmwareMismatch || u.firmwareMismatch.unknown || fwAnywayOpen) && (
        <div className={x.waitingAsk}>
          <BrowserAsk listed={frame.asks.connect.pick} short={frame.short} the={the}>
            {rich(t, 'undo.remove.ask', { pick: <code>{frame.asks.connect.pick}</code> }, { the })}
          </BrowserAsk>
        </div>
      )}
      {!canGoOn && !interruptedHint && canSkip && !u.firmwareMismatch && (
        <p className="small">{wipes ? t('undo.remove.skipWipes', { the, app: frame.app })
          : frame.launcherOffIfSkipped ? t('undo.remove.skipLauncher', { maker: frame.launcherOffIfSkipped, app: frame.app })
          : t('undo.remove.skip', { the, app: frame.app })}</p>
      )}
      <div className={x.undoActs}>
        {u.firmwareMismatch?.unknown ? (
          <>
            <button type="button" className="btn ember" disabled={busy} onClick={() => { void session.click('undo-remove', () => session.undoRemove({ ignoreFirmwareMismatch: true })); }}>
              {t('common.continue')}
            </button>
            <button type="button" className="btn ghost" disabled={busy} onClick={() => { void session.openUndo(); }}>
              {t('failure.chooseAnotherBackup')}
            </button>
          </>
        ) : u.firmwareMismatch ? (
          <>
            {(() => {
              const matchingId = u.firmwareMismatch.matchingId;
              return matchingId ? (
                <>
                  <button
                    type="button"
                    className="btn ember"
                    disabled={busy}
                    onClick={() => { void session.undoUseMatchingBackup(matchingId); }}
                  >
                    {u.checkingId ? t('undo.backup.checkingRow') : t('undo.fwMismatch.useMatching')}
                  </button>
                  <button type="button" className="btn ghost" disabled={busy} onClick={() => { void session.openUndo(); }}>
                    {t('failure.chooseAnotherBackup')}
                  </button>
                </>
              ) : (
                <button type="button" className="btn ember" disabled={busy} onClick={() => { void session.openUndo(); }}>
                  {t('failure.chooseAnotherBackup')}
                </button>
              );
            })()}
          </>
        ) : interruptedHint ? (
          <>
            <button type="button" className="btn ember" disabled={busy} onClick={() => { void session.click('undo-continue', () => session.undoContinueInterrupted()); }}>
              {t('undo.remove.toRecovery')}
            </button>
            <button type="button" className="btn ghost" disabled={busy} onClick={() => { void session.click('undo-remove', () => session.undoRemove()); }}>
              {t('undo.remove.title', { app: frame.app })}
            </button>
          </>
        ) : canGoOn ? (
          <>
            <button type="button" className="btn ember" disabled={busy} onClick={() => { void session.click('undo-continue', () => session.undoContinue()); }}>
              {t('undo.remove.toRecovery')}
            </button>
            <button type="button" className="btn ghost" disabled={busy} onClick={() => { void session.click('undo-remove', () => session.undoRemove()); }}>
              {t('common.tryAgain')}
            </button>
          </>
        ) : stopped && u.tried && canFactory ? (
          <>
            <button type="button" className="btn ember" disabled={busy} onClick={() => { void session.click('undo-remove', () => session.undoRemove()); }}>
              {t('common.tryAgain')}
            </button>
            <button type="button" className="btn ghost" disabled={busy} onClick={() => { void session.click('undo-factory', () => session.undoSwitchToFactory()); }}>
              {t('undo.remove.toFactory')}
            </button>
          </>
        ) : (
          <>
            <button type="button" className="btn ember" disabled={busy} onClick={() => { void session.click('undo-remove', () => session.undoRemove()); }}>
              {stopped ? t('common.tryAgain') : t('undo.remove.title', { app: frame.app })}
            </button>
            {canSkip && (
              <button type="button" className={x.quietLink} disabled={busy} onClick={() => { void session.click('undo-skip', () => session.undoSkipRemove()); }}>
                {skipLabel}
              </button>
            )}
          </>
        )}
      </div>
      {u.firmwareMismatch && !u.firmwareMismatch.unknown && (
        <Collapsible.Root open={fwAnywayOpen} onOpenChange={setFwAnywayOpen} className={x.restoreAnyway}>
          <Collapsible.Trigger className={x.quietLink} disabled={busy}>{t('undo.fwMismatch.anywayToggle')}</Collapsible.Trigger>
          <Collapsible.Content className={x.restoreAnywayBox}>
            <p className="small">{t('undo.fwMismatch.anywayBody')}</p>
            <button
              type="button"
              className="btn ghost"
              disabled={busy}
              onClick={() => {
                setFwAnywayOpen(false);
                void session.click('undo-remove', () => session.undoRemove({ ignoreFirmwareMismatch: true }));
              }}
            >
              {t('undo.fwMismatch.anywayConfirm')}
            </button>
          </Collapsible.Content>
        </Collapsible.Root>
      )}
      <div className={x.undoFootWrap}>
        <Foot busy={busy} />
      </div>
    </section>
  );
}

/** `says`: what to do for each answer, where it isn't set-up's Resume button that goes on. */
function StartupQuestion({ answer, choose, says }: { answer?: StartupScreen; choose: (answer?: StartupScreen) => void; says?: (answer: StartupScreen) => string }) {
  const t = useKilnT();
  const help = says ? answer && says(answer) : answer === 'home' ? t('diagnosis.startup.homeHelp')
    : answer === 'starting' ? t('diagnosis.startup.startingHelp')
    : answer === 'logo' ? t('diagnosis.startup.logoHelp')
    : answer === 'blank' ? t('diagnosis.startup.blankHelp') : t('diagnosis.startup.skip');
  return (
    <div className={x.step} role="group" aria-labelledby="startup-q">
      <b id="startup-q">{t('diagnosis.startup.question')}</b>
      <div className={x.startupAnswers}>
        {(['home', 'starting', 'logo', 'blank'] as const).map((a) => (
          <button type="button" className="btn ghost" key={a} aria-pressed={a === answer}
            onClick={() => { choose(answer === a ? undefined : a); }}>
            {t(`diagnosis.startup.${a}`)}
          </button>
        ))}
      </div>
      <p className="small" role="status">{help}</p>
    </div>
  );
}

/** 9 · When something fails: state first, lamp off, rose 8 px status dot, fix, safe way back, details one click away. */
export function Failure({ s, session, help, frame, base }: { s: WizardState; session: StandardSession; help?: KilnFrame['help']; frame?: Partial<TruthFrame>; base?: string }) {
  const t = useKilnT();
  const st = useSetupT();
  const tx = useText();
  const f = s.failure!;
  const [answer, setAnswer] = useState<StartupScreen>();
  const startup = f.diagnosis?.check === 'startup' && s.flow === 'install' && f.at >= 3 && !f.wrote;
  const [open, setOpen] = useState(false);
  const [anywayOpen, setAnywayOpen] = useState(false);
  const [os, setOs] = useState<ClientOs>('other');
  const restoreAnyway = 'undoRestoreAnyway' in session
    ? () => { void session.click('restore-anyway', () => (session as Session).undoRestoreAnyway()); }
    : undefined;
  useEffect(() => { setOs(detectClientOs()); }, []);
  const maskromReport = f.startOver === 'maskrom' ? reportAvailability(session, s.flow) : undefined;
  const advice = failureAdvice(s, os, frame, t, tx, session.canUndo, maskromReport?.enabled);
  const reportFirst = !!maskromReport?.card && !f.wrote && advice.primaryAction === 'retry';
  const stop = { session, failure: f, log: s.log, flow: s.flow, screen: startup ? answer : undefined };
  useStop(stop, !!f.pendingReset);
  const check = useVersionCheck(session, s, f); // after useStop: the last one with something to say is what a report is about
  const recoveryHelp = f.connectHelp || f.startOver === 'android' ? frame?.recoveryHelp : undefined;
  // a weak cable or port stops a panel's Loader, and its first start too: the screen takes the most power
  const adapterNote = f.serial && f.serial !== 'held' && f.serial !== 'gone' && frame?.recoveryNote?.scope === 'power' ? frame.recoveryNote : undefined;
  const cableNote = (f.startOver || (startup && (answer === 'logo' || answer === 'blank'))) && frame?.recoveryNote?.scope === 'cable'
    ? frame.recoveryNote : undefined;
  const helpNote = startup && cableNote ? powerAdvice(frame) ?? cableNote : cableNote ?? adapterNote;
  const retry = () => {
    if (s.flow === 'install' && f.at >= 3) void session.click('resume', () => session.route('resume'));
    else session.retryConnection();
  };
  const driverGuide = frame?.help?.drivers ?? help?.drivers;
  const notFoundUsb = advice.notFoundSteps.winUsb;
  // the frame's own guide clears a waiting reset or recovery request, nothing else
  const guided = f.pendingReset && f.pendingReset.kind !== 'ask-first';
  const pendingResetHelp = (guided ? help?.pendingReset : undefined) ?? help?.recovery;
  // The frame's own command for restoring by hand sits in More help: open it there, and take the focus along.
  const byHandRef = useRef<HTMLParagraphElement>(null);
  const [byHand, setByHand] = useState(0);
  useEffect(() => { if (byHand) byHandRef.current?.focus(); }, [byHand]);
  const showByHand = () => { setOpen(true); setByHand((n) => n + 1); };
  const proveOriginal = canProveOriginal(frame?.recipe ? { recipe: frame.recipe } : undefined);
  const saved = f.backup && (
    <div className={x.step} role="group" aria-label={f.backup.diagnostic ? t('diagnosis.privateCopy') : t('failure.savedBackup')}>
      {f.backup.diagnostic && <h3>{t('diagnosis.privateCopy')}</h3>}
      <BackupDownload backup={f.backup} session={session} proveOriginal={proveOriginal} />
    </div>
  );
  if (check.screen) return check.screen;
  return (
    <section className="card err" aria-labelledby="h" role="alert">
      <p className={x.eyebrow}>
        <i className={`${x.dot} ${x.dotBad}`} aria-hidden="true" />
        {advice.connectNotFound ? t('failure.eyebrow.notPicked') : s.flow === 'undo' ? t('image.undo.error.title') : t('failure.eyebrow.stopped')}
      </p>
      <h1 id="h">{advice.title}</h1>
      {advice.connectNotFound && f.happened ? (
        <>
          <p className="lede" role="status">{advice.happened}</p>
          <div className={x.notPickedSteps} role="group" aria-labelledby="fix-h">
            <b id="fix-h">{t('failure.whatToDo')}</b>
            <ol className={x.stepList}>
              {notFoundUsb && (
                <li>
                  <span className={x.stepNum} aria-hidden="true">1</span>
                  <div><WindowsUsb afterEmpty setup={notFoundUsb} the={frame?.the ?? `the ${frame?.short ?? ''}`} guide={driverGuide} /></div>
                </li>
              )}
              <li>
                <span className={x.stepNum} aria-hidden="true">{notFoundUsb ? 2 : 1}</span>
                <span>{advice.notFoundSteps.step1}</span>
              </li>
              <li>
                <span className={x.stepNum} aria-hidden="true">{notFoundUsb ? 3 : 2}</span>
                <span>{advice.notFoundSteps.step2}</span>
              </li>
              <li>
                <span className={x.stepNum} aria-hidden="true">{notFoundUsb ? 4 : 3}</span>
                <span>
                  {advice.notFoundSteps.step3}
                  {advice.notFoundSteps.showGuide && !notFoundUsb && driverGuide && (
                    <>
                      {' '}
                      <a className="link" href={driverGuide} target="_blank" rel="noopener">
                        {st('kit.driver.guide')}
                      </a>
                    </>
                  )}
                </span>
              </li>
            </ol>
          </div>
        </>
      ) : f.happened && advice.fix ? (
        <>
          {/* whether the device is safe, always first (docs/design/kiln/system.md, errors) */}
          {f.wrote || f.pendingReset || f.loaderKept || f.recoveryOpen || f.bootCheckStop?.loaderKept ? (
            <Note tone="info" role="status">{advice.happened}</Note>
          ) : (
            <div className={x.plainSafeNote}>
              <Note tone="ok" role="status">{advice.happened}</Note>
            </div>
          )}
          {f.startOver === 'android' && s.flow === 'install' && base && <InstalledAlready session={session} base={base} />}
          {startup ? <StartupQuestion answer={answer} choose={setAnswer} /> : (
            <div className={`fix ${x.fixBlock}`} role="group" aria-labelledby="fix-h">
              <b id="fix-h">{t('failure.fix')}</b>
              <span>{advice.fix}</span>
            </div>
          )}
          {advice.startOver?.title && <p className="small">{tx(advice.startOver.title)}</p>}
          {advice.startOver && (
            <ol className={x.stepList} aria-label={t('connect.steps')}>
              {advice.startOver.steps.map((step, i) => (
                <li key={step}><span className={x.stepNum} aria-hidden="true">{i + 1}</span><span>{frameRich(step)}</span></li>
              ))}
            </ol>
          )}
          {check.stopped}
          {advice.wrongPanel && <PanelsToCompare ids={advice.wrongPanel.compare} />}
          {helpNote && <Note {...noteLook(helpNote === adapterNote ? adapterNote : {})} title={helpNote.title}>{helpNote.body}</Note>}
        </>
      ) : (
        <p className="lede">{tx(f.body)}</p>
      )}
      {recoveryHelp && (
        <Note tone="info" title={recoveryHelp.title}>{recoveryHelp.body}</Note>
      )}
      {!advice.connectNotFound && <DriverNote os={advice.driverOs} line={advice.driver} guide={driverGuide} />}
      {!f.backup?.diagnostic && saved}
      {!f.pendingReset && advice.primaryAction !== 'review' && <StoppedAgain primary={reportFirst} {...stop} />}
      <Collapsible.Root open={open} onOpenChange={setOpen} className="tech">
        {advice.connectNotFound ? (
          <div className={x.notPickedActs}>
            <button type="button" className="btn ember" onClick={retry}>{t('common.tryAgain')}</button>
            <Collapsible.Trigger className={x.quietLink}>{open ? t('failure.lessHelp') : t('failure.moreHelp')}</Collapsible.Trigger>
          </div>
        ) : (
          <Foot back={null}>
            {advice.primaryAction === 'finish-factory' ? (
              <>
                <button type="button" className="btn ember" onClick={() => { void session.undoFactory(); }}>
                  {t('failure.finishFactory')}
                </button>
                {pendingResetHelp && (
                  <a className="btn ghost" href={pendingResetHelp} target="_blank" rel="noopener">{t('failure.getHelp')}</a>
                )}
              </>
            ) : advice.primaryAction === 'help' ? (
              pendingResetHelp ? (
                <a className="btn ghost" href={pendingResetHelp} target="_blank" rel="noopener">{t('failure.getHelp')}</a>
              ) : null
            ) : advice.primaryAction === 'continue-restore' && restoreAnyway ? (
              <button type="button" className="btn ember" disabled={!!s.busy} onClick={restoreAnyway}>{t('failure.continueRestore')}</button>
            ) : check.start ? (
              <button type="button" className="btn ember" disabled={check.busy} onClick={check.start}>{t('versionCheck.start')}</button>
            ) : advice.primaryAction === 'review' && f.diagnosis ? (
              <ReportStop {...stop} />
            ) : advice.primaryAction === 'undo' ? (
              <button type="button" className="btn ember" onClick={() => { void session.undo(); }}>{t('common.undoWithBackup')}</button>
            ) : advice.primaryAction === 'choose-backup' ? (
              <button type="button" className="btn ember" onClick={() => { void session.undo(); }}>{t('failure.chooseAnotherBackup')}</button>
            ) : advice.primaryAction === 'choose-undo' ? (
              <button type="button" className="btn ember" onClick={() => { void session.undo(); }}>{t('failure.chooseRestoreOption')}</button>
            ) : advice.primaryAction === 'choose-panel' ? (
              <Link className="btn ember" href={pickerHref(advice.wrongPanel?.looksLike?.id)}>
                {advice.wrongPanel?.looksLike ? t('wrongPanel.chooseIt', { name: advice.wrongPanel.looksLike.name }) : t('wrongPanel.choose')}
              </Link>
            ) : advice.primaryAction === 'by-hand' ? (
              <button type="button" className="btn ember" onClick={showByHand}>{t('failure.byHand')}</button>
            ) : (
              <button type="button" className={reportFirst ? 'btn ghost' : 'btn ember'} onClick={retry}>{startup ? t('diagnosis.startup.resume') : t('common.tryAgain')}</button>
            )}
            {advice.secondaryChooseBackup && <button type="button" className="btn ghost" onClick={() => { void session.undo(); }}>{t('failure.chooseAnotherBackup')}</button>}
            {advice.secondaryByHand && help?.undoCli && <button type="button" className="btn ghost" onClick={showByHand}>{t('failure.byHand')}</button>}
            {advice.primaryAction === 'help' && advice.secondaryRetry && <button type="button" className="btn ember" onClick={retry}>{t('common.tryAgain')}</button>}
            {advice.primaryAction !== 'help' && advice.secondaryRetry && <button type="button" className="btn ghost" onClick={retry}>{t('common.tryAgain')}</button>}
            {advice.secondaryUndo && <button type="button" className="btn ghost" onClick={() => { void session.undo(); }}>{t('common.undoWithBackup')}</button>}
            <span className={x.helpActions}>
              <Collapsible.Trigger className="link">{open ? t('failure.lessHelp') : t('failure.moreHelp')}</Collapsible.Trigger>
            </span>
          </Foot>
        )}
        <Collapsible.Content className="more">
          {advice.tips.length > 0 && <ol className="tips">{advice.tips.map(([b, tip]) => <li key={b}><b>{b}</b> {tip}</li>)}</ol>}
          {f.raw && <pre className="raw">{f.raw}</pre>}
          {help && !f.wrote && !f.pendingReset && session.canUndo && advice.primaryAction !== 'help' && advice.primaryAction !== 'choose-panel' && advice.primaryAction !== 'undo' && advice.primaryAction !== 'by-hand' && advice.primaryAction !== 'choose-backup' && advice.primaryAction !== 'choose-undo' && advice.primaryAction !== 'continue-restore' && (
            <button type="button" className={`link ${x.moreUndo}`} onClick={() => { void session.undo(); }}>{t('common.undoWithBackup')}</button>
          )}
          {/* its addresses are the chosen panel's: never beside another one */}
          {help?.undoCli && !f.pendingReset && !advice.wrongPanel && <p className="small" ref={byHandRef} tabIndex={-1}>{rich(t, 'failure.cli', { cli: <code>{help.undoCli}</code>, guide: <a className="link" href={help.undo} target="_blank" rel="noopener">{t('failure.cli.guide')}</a> })}</p>}
          <TechLog s={s} />
        </Collapsible.Content>
      </Collapsible.Root>
      {f.bootCheckStop && !f.bootCheckStop.interrupted && restoreAnyway && (
        <Collapsible.Root open={anywayOpen} onOpenChange={setAnywayOpen} className={x.restoreAnyway}>
          <Collapsible.Trigger className={x.quietLink}>
            {f.bootCheckStop.kind === 'unreadable' ? t('failure.restoreUnreadable.toggle') : t('failure.restoreAnyway.toggle')}
          </Collapsible.Trigger>
          <Collapsible.Content className={x.restoreAnywayBox}>
            <p className="small">
              {f.bootCheckStop.kind === 'unreadable' ? t('failure.restoreUnreadable.body') : t('failure.restoreAnyway.body')}
            </p>
            <button type="button" className="btn ghost" disabled={!!s.busy} onClick={restoreAnyway}>
              {f.bootCheckStop.kind === 'unreadable' ? t('failure.restoreUnreadable.confirm') : t('failure.restoreAnyway.confirm')}
            </button>
          </Collapsible.Content>
        </Collapsible.Root>
      )}
      {f.backup?.diagnostic && saved}
      <div className={`${x.footRow} ${x.failureFootRow}`}>
        {/* not beside a main button that goes to the same page */}
        {advice.primaryAction !== 'choose-panel' && !f.wrote && !f.loaderKept && !f.recoveryOpen && !f.bootCheckStop?.loaderKept && <BackButton go={{ href: '/' }} label={t('wrongFrame.chooseAnother')} />}
        {(advice.primaryAction !== 'review' || !f.diagnosis || check.start) && <TroubleReport />}
      </div>
    </section>
  );
}

/** The browser check, as a screen only when it fails. */
/** `children`: what else the frame offers without USB (a download from the device's own browser), as the card's foot. */
export function Browser({ children }: { children?: ReactNode } = {}) {
  const t = useKilnT();
  const [secure, setSecure] = useState(true);
  useEffect(() => { setSecure(isSecureContext); }, []);
  return (
    <section className="card err" aria-labelledby="h">
      <p className={x.eyebrow}>
        <i className={`${x.dot} ${x.dotBad}`} aria-hidden="true" />
        {secure ? t('shell.browser.useChrome') : t('shell.browser.needsHttps')}
      </p>
      <h1 id="h">{secure ? t('browser.title') : t('browser.https.title')}</h1>
      <p className="lede">{secure ? t('browser.body') : t('browser.https.body')}</p>
      {children && <div className="foot"><span /><div className="foot-main">{children}</div></div>}
    </section>
  );
}
