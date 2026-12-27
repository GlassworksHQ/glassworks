'use client';
// The wizard's screens (docs/design/kiln): one idea each, a short heading, at most one line under
// it, one ember button. They read the state and call the session; none keeps hardware state.
import * as Collapsible from '@radix-ui/react-collapsible';
import * as Dialog from '@radix-ui/react-dialog';
import * as RadioGroup from '@radix-ui/react-radio-group';
import { paneById } from '@glassworks/frame-card';
import { INSTALLERS, type DetectedFrame } from '@glassworks/frames/catalog';
import { fmtSize } from '@glassworks/kiln-core';
import Link from 'next/link';
import { BuiltOn, stepCredits } from '../components/Credit';
import { SilentUpdates } from '../components/SilentUpdates';
import { StarOnGitHub } from '../components/StarOnGitHub';
import { LastRun } from '../components/LastRun';
import { useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import type { AppPhase, AskCopy, AskKind, KilnFrame, UndoDepth } from '@glassworks/kiln-core';
import type { StandardFrame } from '../standard/frame';
import { describeBackup, type StandardSession } from '../standard/session';
import type { Session } from './session';
import { Shards } from './Shards';
import { HomeAssistant, Panes, Radio, RadioNext, Wifi } from '../setup/steps';
import { eta, firingSteps, shownUpdates, undoCanFactoryReset, undoCanSkipRemove, undoDepth, undoDepths, undoGivenBack, type Setup, type WizardState, type DoneState } from './state';
import x from './screens.module.css';
import { Foot, TroubleReport } from '../components/Nav';
import { BrowserAsk, DriverNote, Hands, Instructions, Note, Progress, Usually, Wait, clock, type ProgressRow } from '../components/Kit';
import { rich as frameRich } from '../device/rich';
import { useText } from '../i18n/I18n';
import { kilnText, useKilnT } from '../i18n/kiln';
import { useSetupT } from '../i18n/setup';
import { rich } from '../i18n/rich';
import { upperFirst } from '../i18n/made';

type P = { s: WizardState; session: Session; frame: KilnFrame };
/** The standard flow's screens (every frame's steps after its install): any frame's session, the frame as the flow reads it. */
type SP = { s: WizardState; session: StandardSession; frame: StandardFrame };

export type ClientOs = 'win' | 'linux' | 'cros' | 'mac' | 'other';

export function detectClientOs(): ClientOs {
  if (typeof navigator === 'undefined') return 'other';
  const ua = navigator.userAgent;
  if (/Android/.test(ua)) return 'other';
  if (/CrOS/.test(ua)) return 'cros';
  if (/Windows/.test(ua)) return 'win';
  if (/Linux/.test(ua)) return 'linux';
  if (/Macintosh|Mac OS X/.test(ua)) return 'mac';
  return 'other';
}

/** True when Failure represents a cancelled / empty recovery chooser (NotFoundError), never an empty-message SecurityError or USB refusal. */
export function isConnectNotFound(f: WizardState['failure']): boolean {
  return Boolean(f && f.connectHelp && f.at === 1 && !f.wrote && !f.raw && f.title === kilnText('explain.notFound.title'));
}

/** True while Kiln is still identifying / catching the panel over USB or UART before chip/prompt verification passes (install & Undo). */
export function isIdentifying(s: WizardState): boolean {
  return s.screen === 'firing' && s.progress.phase === 'boot' && s.progress.overall > 0 && s.progress.overall < 0.01;
}

/** True when `felPick` uniquely identifies a single Kiln frame across the catalog (rather than a shared loader VID:PID). */
export function hasUniqueLoaderPick(felPick: string): boolean {
  let count = 0;
  for (const inst of Object.values(INSTALLERS)) {
    const pick = (inst.words as { felPick?: string } | undefined)?.felPick;
    if (pick === felPick) count++;
  }
  return count === 1;
}

/** Frame- and OS-specific step texts for Nothing found, shared by the visible list and live screen-reader announcement. */
export function notFoundStepTexts(
  t: ReturnType<typeof useKilnT>,
  os: ClientOs,
  frame?: Pick<KilnFrame, 'drivers' | 'recovery' | 'recoveryMethods'>,
): { step1: string; step2: string; step3: string; showGuide: boolean } {
  const isUart = Boolean(frame?.recovery.uart);
  const step1 = isUart ? t('failure.notPicked.step1.uart') : t('failure.notPicked.step1');
  const step2 = isUart
    ? t('failure.notPicked.step2.uart')
    : frame?.recoveryMethods?.some((m) => m.action === 'adb-loader')
      ? t('failure.notPicked.step2.adb')
      : frame?.recovery.button?.bridge
        ? t('failure.notPicked.step2.bridge')
        : t('failure.notPicked.step2.button');
  if (isUart) {
    if (os === 'win' && frame?.drivers.win) return { step1, step2, step3: frame.drivers.win, showGuide: true };
    if (os === 'linux' && frame?.drivers.linux) return { step1, step2, step3: frame.drivers.linux, showGuide: true };
    return { step1, step2, step3: t('failure.notPicked.step3.uartOther'), showGuide: false };
  }
  if (os === 'win') {
    return {
      step1,
      step2,
      step3: frame?.drivers.winHelp ?? t('failure.notPicked.step3.win'),
      showGuide: true,
    };
  }
  if (os === 'linux') {
    return { step1, step2, step3: t('failure.notPicked.step3.linux'), showGuide: true };
  }
  if (os === 'cros') {
    return { step1, step2, step3: t('failure.notPicked.step3.cros'), showGuide: false };
  }
  if (os === 'mac') {
    return { step1, step2, step3: t('failure.notPicked.step3.mac'), showGuide: false };
  }
  return { step1, step2, step3: t('failure.notPicked.step3.other'), showGuide: false };
}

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

/**
 * 2 · Connect: numbered tickable steps on the Uplight ground beside the recovery stage.
 * While WebUSB's device picker is open (`s.busy === 'connect'` or `loaderRestart.phase === 'busy'`),
 * switches to the dedicated Waiting view showing the browser's device list mockup.
 */
export function Connect({ s, session, frame, onShowRecovery }: P & { onShowRecovery?: (show: boolean) => void }) {
  const t = useKilnT();
  const tx = useText();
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
  const waitingForBrowser = s.busy === 'connect' || restartBusy;

  useEffect(() => {
    onShowRecovery?.(showRecovery);
  }, [showRecovery, onShowRecovery]);

  useEffect(() => {
    if (!session.simulated || !methods?.length) return;
    const wanted = new URLSearchParams(window.location.search).get('method');
    if (wanted && methods.some((m) => m.id === wanted)) setMethodId(wanted);
  }, [session.simulated, methods]);

  const selectMethod = (id: string) => {
    setMethodId(id);
    const next = methods?.find((m) => m.id === id) ?? methods?.[0];
    if (next) onShowRecovery?.(!!next.showRecovery);
    if (s.loaderRestart) session.store.dispatch({ type: 'loader-restart', state: undefined });
  };

  if (waitingForBrowser) {
    const listed = restartBusy ? frame.asks.connect.pick : frame.felPick;
    const isSerial = Boolean(uart && !restartBusy);
    const pickGuidance = restartBusy
      ? rich(t, 'connect.adbLoader.busyBody', { pick: <code>{frame.asks.connect.pick}</code> }, { the })
      : uart
        ? rich(t, 'connect.waiting.pickUart', { pick: <code>{listed}</code> }, { the })
        : adbLoader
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
        <h2 id="h">{isSerial ? t('connect.waiting.title.serial') : t('connect.waiting.title')}</h2>
        <p className="lede">
          {undo
            ? (wipes ? t('connect.undo.wipes') : t('connect.undo.keep'))
            : restartBusy
              ? rich(t, 'connect.adbLoader.busyBody', { pick: <code>{frame.asks.connect.pick}</code> }, { the })
              : isSerial
                ? t('connect.waiting.lede.serial')
                : t('connect.waiting.lede')}
        </p>
        {note && (
          <Note tone="info" title={note.title}>
            {note.body}
            {note.link && <>{' '}<a className="link" href={note.link.href} target="_blank" rel="noopener">{note.link.text}</a></>}
          </Note>
        )}
        <div className={x.waitingAsk}>
          <BrowserAsk listed={listed} short={frame.short} the={the}>
            {pickGuidance}
          </BrowserAsk>
        </div>
        {steps?.length ? (
          <ol className={x.waitingSteps} aria-label={t('connect.steps')}>
            {steps.map((step, idx) => (
              <li key={idx}>
                <span className={x.waitingStepNum} aria-hidden="true">{idx + 1}</span>
                <span>{frameRich(step)}</span>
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

  return (
    <section className="card" aria-labelledby="h">
      <h2 id="h">{t('connect.title')}</h2>
      <p className="lede">{undo
        ? (wipes ? t('connect.undo.wipes') : t('connect.undo.keep'))
        : frame.recipe.fel.checkpoint ? t('connect.install.checkpoint')
        : t('connect.install')}</p>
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
      {steps?.length ? (
        <div className={x.ticksWrap}>
          <Instructions key={`${frame.id}:${method?.id ?? ''}`} steps={steps.map((step) => frameRich(step))} label={t('connect.steps')} />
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

      {(needsAdbRestart || (adbLoader && restarted) || (!undo && s.changed && s.changed !== 'unknown')) && (
        <div className="row">
          {needsAdbRestart && (
            <button type="button" className="btn ghost" disabled={!!s.busy || restartBusy} onClick={() => { void session.click('connect', () => session.connectFel()); }}>
              {t('connect.adbLoader.already')}
            </button>
          )}
          {adbLoader && restarted && (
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

      <LastRun />

      <div className={x.connectFoot}>
        <Foot keepOrder back={undo && s.undo.appsBack ? { run: () => { void session.click('undo', () => session.openUndo()); } } : undefined} busy={!!s.busy || restartBusy}>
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
      <h2 id="h">{t('wrongFrame.heading', { name: detected.name })}</h2>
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
        <Link className={x.quietLink} href="/" onClick={onHome}>
          {t('wrongFrame.chooseAnother')}
        </Link>
      </div>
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
        <Dialog.Content className={`sheet confirmation ${x.turnSheet}`} onEscapeKeyDown={(e) => { e.preventDefault(); }} onPointerDownOutside={(e) => { e.preventDefault(); }}>
          {copy && <>
            <span className={x.turnEyebrow}><i className={`${x.dot} ${x.dotWarn} ${x.dotPulse}`} aria-hidden="true" />{t('wizard.yourTurn')}</span>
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
  const uartPowerStep = frame.recovery.uart && frame.recovery.power ? frame.recoverySteps?.at(-1) : undefined;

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
        <h2 id="h">{heading}</h2>
        <p className="lede">{t('connect.found.lede')}</p>
        <div className={x.foundRow} role="status">
          <i className={x.foundSpin} aria-hidden="true" />
          <div className={x.foundCopy}>
            <span>{stepText}</span>
            {stepSub && <small className={x.foundStepSub}>{stepSub}</small>}
          </div>
        </div>
        {uartPowerStep && identifying && (
          <Note tone="info" title={t('connect.checking.uartTitle', { the })}>
            {frameRich(uartPowerStep)}
          </Note>
        )}
        <p className="small">{t('connect.found.keepPlugged')}</p>
        <div className={x.foundFoot}>
          <span>{hasNextPrompt ? t('connect.found.nextPrompt') : t('connect.found.auto')}</span>
          <TechLog s={s} />
        </div>
      </section>
    );
  }

  const steps = firingSteps(s, frame.short, writesLoader);
  const at = steps.findIndex((m) => !m.done);
  const undo = s.flow === 'undo';
  const pct = Math.floor(s.progress.overall * 100);
  const end = s.progress.overall >= 0.996;
  const elapsedSec = s.progress.started ? Math.max(0, Math.floor((now - s.progress.started) / 1000)) : 0;
  // how long a step usually takes, where the frame's words say: the restart is the install's first boot
  const time = (m: (typeof steps)[number]) => (!undo && m.step ? frame.time?.steps?.[m.step] : undefined);
  const rows: ProgressRow[] = steps.map((m, i) => ({ id: m.text, label: tx(m.text), state: m.done ? 'done' : i === at ? (s.ask ? 'turn' : 'now') : 'next', ...(time(m) ? { time: time(m) } : {}) }));
  const hasFullBackup = Boolean(s.backupSavedThisRun && s.backup && !s.backup.checkpoint);
  const inLoader = !undo && s.progress.overall <= 0.05;
  const remainingText = s.ask ? '' : remainingTimeText(t, s, now);
  const showUndoChecking = undo && !identifying && !end && s.progress.overall >= 0.01 && s.progress.overall < 0.98;
  const waitingForUartPower = Boolean(uartPowerStep && identifying);
  const safetyNote = undo
    ? t('firing.note.undo')
    : hasFullBackup
      ? t('firing.note.saved')
      : inLoader && writesLoader
        ? (frame.recipe.fel.checkpoint ? t('firing.note.checkpoint') : t('firing.note.loader'))
        : t('firing.note.backup', { short: frame.short });

  return (
    <section className="card" aria-labelledby="h">
      <h2 id="h">{undo ? (end ? t('undo.restoring.done') : t('undo.restoring.title')) : (end ? t('firing.done') : t('firing.keepPluggedIn'))}</h2>
      <p className="lede">
        {end
          ? (undo ? t('undo.restoring.restarting') : t('firing.startingUp'))
          : waitingForUartPower
            ? t('connect.checking.uartLede', { the })
            : (undo ? t('undo.restoring.lede') : t('firing.lede'))}
      </p>

      {waitingForUartPower && uartPowerStep && (
        <Note tone="info" title={t('connect.checking.uartTitle', { the })}>
          {frameRich(uartPowerStep)}
        </Note>
      )}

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

      {/* what keeps the person safe while it writes (issue 672): never claim backup saved before a full backup is confirmed */}
      <p className={x.safetyLine}>
        <i className={`${x.dot} ${!undo && !hasFullBackup ? x.dotWarn : ''}`} aria-hidden="true" />
        <span>{safetyNote}</span>
      </p>

      {!undo && s.backupSavedThisRun && s.backup && !s.backup.checkpoint && (
        <div className={x.step} role="group" aria-label={t('firing.savedBackup')}>
          <BackupDownload backup={describeBackup(s.backup)} session={session} stopped />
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
      <h2 id="h">{setup.update && !setup.apply ? t('app.update.title', { app: frame.app }) : t('app.settings.title')}</h2>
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

export function Waiting({ setup }: { setup: Extract<Setup, { phase: 'waiting' }> }) {
  const t = useKilnT();
  const tx = useText();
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
        <button type="button" className={stopped || backup.diagnostic ? 'btn ghost' : 'btn ember'} disabled={preparing} aria-describedby="backup-info" onClick={() => { void saveBackup(); }}>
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
 * 7 · Done: calm Uplight completion with cool sky-to-violet light on the panel stage.
 * Backup download remains the single ember action when present; otherwise Back to Kiln leads.
 */
export function Done({ s, session, frame, children }: SP & { children?: ReactNode }) {
  const t = useKilnT();
  const tx = useText();
  const d = s.done!;
  return (
    <section className="card" aria-labelledby="h">
      <p className={x.eyebrow}>
        <i className={x.dot} aria-hidden="true" />
        {s.flow === 'undo' ? t('undo.done.eyebrow') : t('shell.complete')}
      </p>
      <h2 id="h">{tx(d.title)}</h2>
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

/** 9 · When something fails: state first, lamp off, rose 8 px status dot, fix, safe way back, details one click away. */
export function Failure({ s, session, help, frame }: { s: WizardState; session: StandardSession; help?: KilnFrame['help']; frame?: Pick<KilnFrame, 'drivers' | 'help' | 'recovery' | 'recoveryHelp' | 'recoveryMethods'> }) {
  const t = useKilnT();
  const st = useSetupT();
  const tx = useText();
  const f = s.failure!;
  const [open, setOpen] = useState(false);
  const [os, setOs] = useState<ClientOs>('other');
  useEffect(() => { setOs(detectClientOs()); }, []);
  const driverOs: 'win' | 'linux' | 'other' = os === 'win' || os === 'linux' ? os : 'other';
  const driver = f.connectHelp && frame && driverOs !== 'other'
    ? (driverOs === 'win' ? (frame.drivers.winHelp ?? frame.drivers.win) : frame.drivers.linux)
    : undefined;
  const recoveryHelp = f.connectHelp ? frame?.recoveryHelp : undefined;
  const retry = () => {
    if (s.flow === 'install' && f.at >= 3) void session.click('resume', () => session.route('resume'));
    else session.retryConnection();
  };
  const connectNotFound = isConnectNotFound(f);
  const driverGuide = frame?.help.drivers ?? help?.drivers;
  const steps = notFoundStepTexts(t, os, frame);
  const deniedWithoutDriver = !driver && f.title === kilnText('explain.denied.title');
  const fixText = deniedWithoutDriver ? t('explain.denied.fixNoDriver') : tx(f.fix ?? '');
  return (
    <section className="card err" aria-labelledby="h" role="alert">
      <p className={x.eyebrow}>
        <i className={`${x.dot} ${x.dotBad}`} aria-hidden="true" />
        {connectNotFound ? t('failure.eyebrow.notPicked') : t('failure.eyebrow.stopped')}
      </p>
      <h2 id="h">{tx(f.title)}</h2>
      {connectNotFound && f.happened ? (
        <>
          <p className="lede" role="status">{tx(f.happened)}</p>
          <div className={x.notPickedSteps} role="group" aria-labelledby="fix-h">
            <b id="fix-h">{t('failure.whatToDo')}</b>
            <ol className={x.stepList}>
              <li>
                <span className={x.stepNum} aria-hidden="true">1</span>
                <span>{steps.step1}</span>
              </li>
              <li>
                <span className={x.stepNum} aria-hidden="true">2</span>
                <span>{steps.step2}</span>
              </li>
              <li>
                <span className={x.stepNum} aria-hidden="true">3</span>
                <span>
                  {steps.step3}
                  {steps.showGuide && driverGuide && (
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
      ) : f.happened && f.fix ? (
        <>
          {/* whether the device is safe, always first (docs/design/kiln/system.md, errors) */}
          {f.wrote ? (
            <Note tone="info" role="status">{tx(f.happened)}</Note>
          ) : (
            <div className={x.plainSafeNote}>
              <Note tone="ok" role="status">{tx(f.happened)}</Note>
            </div>
          )}
          <div className={`fix ${x.fixBlock}`} role="group" aria-labelledby="fix-h">
            <b id="fix-h">{t('failure.fix')}</b>
            <span>{fixText}</span>
          </div>
        </>
      ) : (
        <p className="lede">{tx(f.body)}</p>
      )}
      {recoveryHelp && (
        <Note tone="info" title={recoveryHelp.title}>{recoveryHelp.body}</Note>
      )}
      {!connectNotFound && <DriverNote os={driverOs} line={driver} guide={driverGuide} />}
      {f.backup && (
        <div className={x.step} role="group" aria-label={t('failure.savedBackup')}>
          <BackupDownload backup={f.backup} session={session} stopped />
        </div>
      )}
      <Collapsible.Root open={open} onOpenChange={setOpen} className="tech">
        {connectNotFound ? (
          <div className={x.notPickedActs}>
            <button type="button" className="btn ember" onClick={retry}>{t('common.tryAgain')}</button>
            <Collapsible.Trigger className={x.quietLink}>{open ? t('failure.lessHelp') : t('failure.moreHelp')}</Collapsible.Trigger>
          </div>
        ) : (
          <Foot back={null}>
            <span className={x.helpActions}>
              <Collapsible.Trigger className="link">{open ? t('failure.lessHelp') : t('failure.moreHelp')}</Collapsible.Trigger>
            </span>
            <span className={x.recoveryActions}>
              {f.wrote
                ? <button type="button" className="btn ember" onClick={() => { void session.undo(); }}>{t('common.undoWithBackup')}</button>
                : <button type="button" className="btn ember" onClick={retry}>{t('common.tryAgain')}</button>}
              {f.wrote && <button type="button" className="btn ghost" onClick={retry}>{t('common.tryAgain')}</button>}
            </span>
          </Foot>
        )}
        <Collapsible.Content className="more">
          <ol className="tips">{f.tips.map(([b, tip]) => <li key={b}><b>{tx(b)}</b> {tx(tip)}</li>)}</ol>
          {f.raw && <pre className="raw">{f.raw}</pre>}
          {help && !f.wrote && session.canUndo && (
            <button type="button" className="link" onClick={() => { void session.undo(); }}>{t('common.undoWithBackup')}</button>
          )}
          {help && <p className="small">{rich(t, 'failure.cli', { cli: <code>{help.undoCli}</code>, guide: <a className="link" href={help.undo} target="_blank" rel="noopener">{t('failure.cli.guide')}</a> })}</p>}
          <TechLog s={s} />
        </Collapsible.Content>
      </Collapsible.Root>
      <div className={`${x.footRow} ${x.failureFootRow}`}>
        {!f.wrote && <Link className={x.quietLink} href="/">{t('wrongFrame.chooseAnother')}</Link>}
        <TroubleReport />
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
      <h2 id="h">{secure ? t('browser.title') : t('browser.https.title')}</h2>
      <p className="lede">{secure ? t('browser.body') : t('browser.https.body')}</p>
      {children && <div className="foot"><span /><div className="foot-main">{children}</div></div>}
    </section>
  );
}
