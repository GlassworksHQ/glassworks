'use client';
// The wizard for one frame: the Uplight shell, the stage in the light, the screen for the current state,
// the "your turn" sheet, and live announcements. The routes are useRouteSync's; the leave-page warning and
// the wake lock are LeaveGuard's (root layout), so they hold on every route.
import { useDisplayFrame } from '../i18n/frameNames';
import { useEffect, useState, useSyncExternalStore } from 'react';
import { wizardDiagnostic } from '../report/sessionDiagnostic';
import type { BenchDetails } from '../report/progress';
import { Shell, useBrowserChip } from '../components/Shell';
import { DevicePreviewStage, PanelStage, RecoveryStage, StackStage } from '../components/UplightStage';
import type { KilnFrame } from '@glassworks/kiln-core';
import { useText } from '../i18n/I18n';
import { kilnText, useKilnT } from '../i18n/kiln';
import { hostOs } from './explain';
import { Browser, Connect, Done, Failure, Firing, SetUp, Undo, UndoRemove, WrongFrameScreen, YourTurn, detectClientOs, isConnectNotFound, isFoundState, isIdentifying, notFoundStepTexts } from './screens';
import type { Session } from './session';
import { ROUTES, status } from './routes';
import { milestones, rail, shownUpdates, stackLevel, type RailStep, type WizardState } from './state';
import type { SilentWords } from '../components/SilentUpdates';

type T = ReturnType<typeof useKilnT>;
type Tx = ReturnType<typeof useText>;

/** What Remote Bench is told of the wizard's state (Shell's `bench`): English, as its log is. Shared with the standard flow's page. */
export function benchOf(s: WizardState): BenchDetails {
  const phase = s.ask ? 'Connect ' + s.ask.kind : s.screen === 'setup' ? s.setup.phase
    : s.screen === 'firing' ? s.progress.phase : s.screen;
  return { log: s.log, phase, fraction: s.screen === 'firing' ? s.progress.overall : undefined };
}

/** What a screen reader hears as the wizard moves on. Shared with the standard flow's page (`askTitle`/`pick`: its ask). */
export function announce(
  t: T,
  tx: Tx,
  s: WizardState,
  ask?: { title: string; pick: string },
  milestone?: { text: string; done: boolean },
  silent?: Record<string, SilentWords>,
  frame?: Pick<KilnFrame, 'drivers' | 'recovery' | 'recoveryMethods'>,
): string {
  if (s.ask && ask) return t('wizard.announce.ask', { title: ask.title, pick: ask.pick });
  if (s.screen === 'firing') {
    if (isIdentifying(s)) return t('connect.checking.title');
    if (!milestone) return '';
    return milestone.done ? t('wizard.announce.stepDone', { step: tx(milestone.text) }) : t('wizard.announce.step', { step: tx(milestone.text) });
  }
  if (s.screen === 'error') {
    if (isConnectNotFound(s.failure)) {
      const os = detectClientOs();
      const steps = notFoundStepTexts(t, os, frame);
      const happened = tx(s.failure?.happened ?? '');
      const body = `${happened} ${steps.step1} ${steps.step2} ${steps.step3}`.trim();
      return t('wizard.announce.error', { title: tx(s.failure?.title ?? ''), body });
    }
    const os = hostOs();
    const hasDriver = os === 'win' ? Boolean(frame?.drivers.win) : os === 'linux' ? Boolean(frame?.drivers.linux) : false;
    if (!hasDriver && s.failure?.title === kilnText('explain.denied.title')) {
      const body = `${tx(s.failure.happened)} ${t('explain.denied.fixNoDriver')}`.trim();
      return t('wizard.announce.error', { title: tx(s.failure.title), body });
    }
    return t('wizard.announce.error', { title: tx(s.failure?.title ?? ''), body: tx(s.failure?.body ?? '') });
  }
  if (s.screen === 'done') {
    if (!s.done) return '';
    const updates = shownUpdates(s.done, silent);
    return updates ? t('wizard.announce.doneUpdates', { title: tx(s.done.title), word: updates.word }) : t('wizard.announce.done', { title: tx(s.done.title) });
  }
  return '';
}

/**
 * The wizard's rail with its way back (docs/design/kiln/navigation.md): from Connect to the picker, and on Undo back to
 * Backup (and Remove Glassworks when it was skipped), while nothing runs. Once the new software is written, the steps
 * before are locked.
 */
export function wizardNav(s: WizardState, session: Session): RailStep[] {
  const idle = status(s) === 'idle' && !s.busy;
  const written = s.wrote || (s.flow === 'install' && (s.screen === 'setup' || s.screen === 'done'));
  return rail(s, session.standard.steps).map((x, i) => {
    if (x.mark !== 'done') return x;
    if (idle && s.flow === 'install' && s.screen === 'connect' && i === 0) return { ...x, go: { href: '/' } };
    if (idle && s.flow === 'undo' && (s.screen === 'undo-remove' || s.screen === 'connect')) {
      if (i === 0) return { ...x, go: { run: () => void session.click('undo', () => session.openUndo()) } };
      if (i === 1 && s.screen === 'connect' && !s.undo.appsBack) return { ...x, go: { run: () => session.undoBackToRemove() } };
    }
    return written && s.flow === 'install' && i < 3 ? { ...x, lock: true } : x;
  });
}

function wizardStage(
  s: WizardState,
  frame: KilnFrame,
  unsupported: boolean,
  connectShowsRecovery: boolean,
  t: T,
) {
  if (unsupported) {
    return <StackStage lamp={{ off: true }} ember={[0, 0, 0]} />;
  }
  if (s.wrongFrame) {
    return <DevicePreviewStage frameId={s.wrongFrame.id} dim off label={s.wrongFrame.name} />;
  }
  if (s.screen === 'connect') {
    if (!connectShowsRecovery) {
      return <DevicePreviewStage frameId={frame.id} label={frame.name} />;
    }
    const waiting = s.busy === 'connect' || s.loaderRestart?.phase === 'busy';
    return (
      <RecoveryStage
        data={frame.recovery}
        pose={waiting ? 'waiting' : 'play'}
        lamp={{ height: waiting ? 0.68 : 0.56 }}
      />
    );
  }
  const canProveOriginal = frame.recipe.backup.restore.includes('boot');
  const backupPlateLabel = canProveOriginal ? t('stage.yourOriginal') : t('stage.yourBackup');

  if (s.screen === 'firing') {
    const writesLoader = Boolean(frame.recipe.fel.writes);
    if (isFoundState(s, writesLoader)) {
      if (!connectShowsRecovery) {
        return <DevicePreviewStage frameId={frame.id} label={frame.name} />;
      }
      return <RecoveryStage data={frame.recovery} pose="found" lamp={{ height: 0.92 }} />;
    }
    const overall = s.progress.overall;
    if (s.flow === 'undo') {
      const done = overall >= 0.98;
      return (
        <StackStage
          lamp={{ height: 0.42 + 0.58 * overall }}
          ember={[done ? 0 : 1, 0, 0]}
          originalInStack={{ at: done ? 'bottom' : 'mid', label: backupPlateLabel }}
        />
      );
    }
    const cool = overall >= 0.996;
    // Show a backup plate only once a full non-checkpoint backup is confirmed in this run; say "Your original" only when metadata proves it.
    const confirmedFull = Boolean(s.backupSavedThisRun && s.backup && !s.backup.checkpoint);
    const provedOriginal = confirmedFull && canProveOriginal && !s.backup?.bootWasPatched;
    return (
      <StackStage
        lamp={{ height: 0.42 + 0.58 * overall, cool }}
        ember={[1, overall >= 0.6 || s.wrote ? 1 : 0, 0]}
        coolTop={cool}
        aside={confirmedFull ? 'kept' : 'none'}
        asideLabel={provedOriginal ? t('stage.yourOriginal') : t('stage.yourBackup')}
      />
    );
  }
  if (s.screen === 'setup') {
    const wifiSsid = s.setup.phase === 'wifi'
      ? (s.setup.joining
          ? (s.setup.joining.step === 'ok' ? s.setup.joining.ssid : undefined)
          : s.setup.on?.ssid)
      : undefined;
    const subtitle = wifiSsid ? t('stage.connectedTo', { ssid: wifiSsid }) : undefined;
    return <PanelStage frameId={frame.id} awake={false} subtitle={subtitle} lamp={{ height: 1 }} />;
  }
  if (s.screen === 'done') {
    if (s.flow === 'undo') {
      return <StackStage lamp={{ height: 0.64 }} ember={[0, 0, 0]} originalInStack={{ at: 'bottom', label: backupPlateLabel }} />;
    }
    return <PanelStage frameId={frame.id} awake lamp={{ height: 1, cool: true }} />;
  }
  if (s.screen === 'undo' || s.screen === 'undo-remove') {
    const undoRefused = s.undo.note?.kind === 'err' && !s.undo.note.usable;
    const undoPassedCheck = s.undo.ready && !undoRefused && (
      s.screen === 'undo-remove' || s.undo.appsBack || Boolean(s.undo.locked) || s.undo.note?.kind === 'ok'
    );
    const showKept = s.undo.ready && !undoRefused;
    return (
      <StackStage
        lamp={{ height: showKept ? 0.42 : 0.24 }}
        ember={[0, 0, 0]}
        coolTop
        aside={showKept ? 'kept' : undoRefused ? 'none' : 'missing'}
        asideLabel={undoPassedCheck && canProveOriginal ? t('stage.yourOriginal') : t('stage.yourBackup')}
      />
    );
  }
  // Error / stopped screen: fire goes out
  if (s.failure?.at === 1 && !s.failure.wrote) {
    if (!connectShowsRecovery) {
      return <DevicePreviewStage frameId={frame.id} dim off label={frame.name} />;
    }
    return <RecoveryStage data={frame.recovery} pose="stopped" lamp={{ off: true }} dim />;
  }
  const hasConfirmedErrorBackup = Boolean(
    s.failure?.backup &&
    !s.failure.backup.diagnostic &&
    s.backup &&
    !s.backup.checkpoint,
  );
  const errorProvedOriginal = hasConfirmedErrorBackup && canProveOriginal && !s.backup?.bootWasPatched;
  return (
    <StackStage
      lamp={{ off: true }}
      ember={[0, 0, 0]}
      aside={hasConfirmedErrorBackup ? 'kept' : 'none'}
      asideLabel={errorProvedOriginal ? t('stage.yourOriginal') : t('stage.yourBackup')}
    />
  );
}

export function Wizard({ session, frame: source, base }: { session: Session; frame: KilnFrame; base: string }) {
  const frame = useDisplayFrame(source);
  const s = useSyncExternalStore(session.store.subscribe, session.store.get, session.store.get);
  const chip = useBrowserChip();
  const t = useKilnT();
  const tx = useText();
  const bench = benchOf(s);
  const defaultShowRecovery = frame.recoveryMethods?.[0] ? !!frame.recoveryMethods[0].showRecovery : true;
  const [connectShowsRecovery, setConnectShowsRecovery] = useState(defaultShowRecovery);

  useEffect(() => {
    document.title = s.ask ? t('wizard.title.ask', { name: frame.name }) : t('wizard.title', { name: frame.name });
  }, [s.ask, frame, t]);

  const p = { s, session, frame };
  const sp = { s, session, frame: useDisplayFrame(session.standard) };
  const the = frame.the ?? `the ${frame.short}`;
  const lock = s.screen === 'firing' || s.screen === 'error' ? t('wizard.lock.writing', { the }) : t('wizard.lock', { the });
  const unsupported = chip?.kind === 'bad';
  const stage = wizardStage(s, frame, unsupported, connectShowsRecovery, t);
  const isConnectHowto = !unsupported && !s.wrongFrame && s.screen === 'connect' && connectShowsRecovery;
  const foundHandoff = !unsupported && !s.wrongFrame && isFoundState(s, Boolean(frame.recipe.fel.writes));
  const rawSteps = wizardNav(s, session);
  // Display-only rail adjustment: keep Connect highlighted on the transient Found screen until Installing begins.
  const displaySteps = foundHandoff && rawSteps.length >= 3
    ? rawSteps.map((st, idx) => (idx === 1 ? { ...st, mark: 'now' as const } : idx === 2 ? { ...st, mark: 'todo' as const } : st))
    : rawSteps;

  return (
    <Shell
      bench={bench}
      diagnostic={wizardDiagnostic(s)}
      steps={displaySteps}
      lock={lock}
      level={stackLevel(s)}
      error={s.screen === 'error' || !!s.wrongFrame}
      chip={s.ask ? { kind: 'work', text: t('wizard.yourTurn') } : chip}
      stage={stage}
      howto={isConnectHowto}
      href={status(s) === 'idle' ? (r) => base + ROUTES[r] + (session.simulated && typeof location !== 'undefined' ? location.search : '') : undefined}
    >
      {unsupported ? <Browser />
        : s.wrongFrame ? (
          <WrongFrameScreen
            detected={s.wrongFrame}
            expectedName={frame.name}
            onSwitch={() => { session.close(); }}
            onDismiss={() => { session.dismissWrongFrame(); }}
            onHome={() => { session.dismissWrongFrame(); }}
          />
        )
        : s.screen === 'connect' ? <Connect {...p} onShowRecovery={setConnectShowsRecovery} />
        : s.screen === 'firing' ? <Firing {...p} />
        : s.screen === 'setup' ? <SetUp {...sp} />
        : s.screen === 'done' ? <Done {...sp} />
        : s.screen === 'undo' ? <Undo {...p} />
        : s.screen === 'undo-remove' ? <UndoRemove {...p} />
        : <Failure s={s} session={session} help={frame.help} frame={frame} />}
      <YourTurn s={s} session={session} asks={frame.asks} />
      <p className="visually-hidden" aria-live="polite">{announce(t, tx, s, s.ask && frame.asks[s.ask.kind], milestones(s, frame.short, !!frame.recipe.fel.writes).at(-1), sp.frame.silent, frame)}</p>
    </Shell>
  );
}
