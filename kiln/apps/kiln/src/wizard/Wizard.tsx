'use client';
// The wizard for one frame: the Uplight shell, the stage in the light, the screen for the current state,
// the "your turn" sheet, and live announcements. The routes are useRouteSync's; the leave-page warning and
// the wake lock are LeaveGuard's (root layout), so they hold on every route.
import { useDisplayFrame } from '../i18n/frameNames';
import { useEffect, useState, useSyncExternalStore } from 'react';
import { reportAvailability } from '../report/CheckDetails';
import { wizardDiagnostic } from '../report/sessionDiagnostic';
import type { BenchDetails } from '../report/progress';
import { Shell, useBrowserChip } from '../components/Shell';
import { useInstallSupport } from '../components/browserSupport';
import { WizardReadingGuide } from '../components/ReadingGuide';
import { DevicePreviewStage, PanelStage, RecoveryStage, StackStage } from '../components/UplightStage';
import type { KilnFrame } from '@glassworks/kiln-core';
import { useText } from '../i18n/I18n';
import { useKilnT } from '../i18n/kiln';
import { Browser, Connect, Done, Failure, Firing, SetUp, StorageCopy, Undo, UndoRemove, NeedsInstallScreen, SamePanelScreen, WrongFrameScreen, YourTurn, askTitle, isFoundState, switchOnWords } from './screens';
import { backupTruth, canProveOriginal, detectClientOs, doneTitle, failureAdvice, isIdentifying, showsPanelWelcome, undoTruth, type TruthFrame } from './truth';
import type { Session } from './session';
import { ROUTES, status } from './routes';
import { installedSays } from './Installed';
import { milestones, rail, shownUpdates, stackLevel, type RailStep, type WizardState } from './state';
import type { SilentWords } from '../components/SilentUpdates';

type T = ReturnType<typeof useKilnT>;
type Tx = ReturnType<typeof useText>;

/** What Remote Bench is told of the wizard's state (Shell's `bench`): English, as its log is. Shared with the standard flow's page. */
export function benchOf(s: WizardState): BenchDetails {
  const phase = s.ask ? 'Connect ' + s.ask.kind : s.screen === 'setup' ? s.setup.phase
    : s.screen === 'firing' ? s.progress.phase : s.screen;
  let failure: BenchDetails['failure'];
  if (s.screen === 'error' && s.failure) {
    failure = {
      title: s.failure.title,
      detail: s.failure.happened ?? s.failure.body,
      raw: s.failure.raw || undefined,
      wrote: s.failure.wrote,
      check: s.failure.diagnosis?.check,
      during: s.failure.diagnosis?.during,
      loader: s.failure.diagnosis?.loader,
      status: s.failure.diagnosis?.status,
      asset: s.failure.diagnosis?.asset,
    };
  } else if (s.screen === 'setup' && s.setup.phase === 'settings' && s.setup.error) {
    failure = { detail: s.setup.error };
  } else if (s.screen === 'setup' && s.setup.phase === 'wifi' && s.setup.joining?.error) {
    let detail = s.setup.joining.error;
    for (const ssid of [s.setup.joining.ssid, s.setup.on?.ssid]) {
      if (ssid) detail = detail.replaceAll(ssid, '[redacted]');
    }
    failure = { detail };
  } else if (s.screen === 'connect' && s.loaderRestart?.phase === 'err' && s.loaderRestart.message) {
    failure = { detail: s.loaderRestart.message };
  }
  return { log: s.log, phase, fraction: s.screen === 'firing' ? s.progress.overall : undefined, failure };
}

/** What a screen reader hears as the wizard moves on. Shared with the standard flow's page (`askTitle`/`pick`: its ask). */
export function announce(
  t: T,
  tx: Tx,
  s: WizardState,
  ask?: { title: string; pick: string },
  milestone?: { text: string; done: boolean },
  silent?: Record<string, SilentWords>,
  frame?: Partial<TruthFrame>,
  canUndo = false,
  reportsEnabled = false,
): string {
  if (s.ask && ask) return t('wizard.announce.ask', { title: ask.title, pick: ask.pick });
  if (s.needsInstall) return t('needsInstall.title');
  if (s.screen === 'setup' && s.setup.phase === 'later') return t('later.title');
  if (s.screen === 'firing') {
    if (s.heard !== undefined && frame?.recovery) {
      const { title, todo } = switchOnWords(t, s.heard, { short: '', ...frame, recovery: frame.recovery });
      return `${title}. ${todo}`;
    }
    if (isIdentifying(s)) return t('connect.checking.title');
    if (!milestone) return '';
    return milestone.done ? t('wizard.announce.stepDone', { step: tx(milestone.text) }) : t('wizard.announce.step', { step: tx(milestone.text) });
  }
  if (s.screen === 'error') {
    const advice = failureAdvice(s, detectClientOs(), frame, t, tx, canUndo, reportsEnabled);
    return t('wizard.announce.error', { title: advice.title, body: advice.announceBody });
  }
  if (s.screen === 'done') {
    if (!s.done) return '';
    const title = s.flow === 'install' ? installedSays(t, s) : doneTitle(s.done, canProveOriginal(frame?.recipe ? { recipe: frame.recipe } : undefined), t, tx);
    const updates = shownUpdates(s.done, silent);
    return updates ? t('wizard.announce.doneUpdates', { title, word: updates.tone === 'y' ? t('done.updates.on') : tx(updates.word) }) : t('wizard.announce.done', { title });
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
  const written = !s.needsInstall && (s.wrote || (s.flow === 'install' && (s.screen === 'setup' || s.screen === 'done')));
  // where the erase takes the app along, there is no step for removing it
  const noRemove = s.flow === 'undo' && !session.undoRemovesFirst;
  return rail(s, session.standard.steps).map((x, i) => {
    if (x.mark !== 'done') return x;
    if (idle && s.flow === 'install' && (s.screen === 'connect' || s.needsInstall) && i === 0) return { ...x, go: { href: '/' } };
    if (idle && s.flow === 'undo' && (s.screen === 'undo-remove' || s.screen === 'connect')) {
      if (i === 0) return { ...x, go: { run: () => void session.click('undo', () => session.openUndo()) } };
      if (i === 1 && s.screen === 'connect' && !s.undo.appsBack && !s.undo.resetWaiting) return { ...x, go: { run: () => { session.undoBackToRemove(); } } };
    }
    return written && s.flow === 'install' && i < 3 ? { ...x, lock: true } : x;
  }).filter((_, i) => !(noRemove && i === 1));
}

function wizardStage(
  s: WizardState,
  frame: KilnFrame,
  unsupported: boolean,
  connectShowsRecovery: boolean,
  t: T,
  touch?: boolean,
) {
  if (unsupported) {
    return <StackStage lamp={{ off: true }} ember={[0, 0, 0]} />;
  }
  if (s.wrongFrame) {
    return <DevicePreviewStage frameId={s.wrongFrame.id} dim off label={s.wrongFrame.name} />;
  }
  if (s.needsInstall) return <DevicePreviewStage frameId={frame.id} label={frame.name} />;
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
  const proveOrig = canProveOriginal(frame);
  const backupPlateLabel = proveOrig ? t('stage.yourOriginal') : t('stage.yourBackup');

  if (s.screen === 'firing') {
    if (s.heard !== undefined) return <RecoveryStage data={frame.recovery} pose="waiting" lamp={{ height: 0.68 }} />;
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
    const bTruth = backupTruth(s, frame);
    return (
      <StackStage
        lamp={{ height: 0.42 + 0.58 * overall, cool }}
        ember={[1, overall >= 0.6 || s.wrote ? 1 : 0, 0]}
        coolTop={cool}
        aside={bTruth.hasFullBackup ? 'kept' : 'none'}
        asideLabel={bTruth.isProvedOriginal ? t('stage.yourOriginal') : t('stage.yourBackup')}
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
    const caption = showsPanelWelcome(s, touch) ? t('stage.lookUp') : undefined;
    return <PanelStage frameId={frame.id} awake={false} subtitle={subtitle} caption={caption} lamp={{ height: 1 }} />;
  }
  if (s.screen === 'done') {
    if (s.flow === 'undo') {
      return <StackStage lamp={{ height: 0.64 }} ember={[0, 0, 0]} originalInStack={{ at: 'bottom', label: backupPlateLabel }} />;
    }
    return <PanelStage frameId={frame.id} awake lamp={{ height: 1, cool: true }} />;
  }
  if (s.screen === 'undo' || s.screen === 'undo-remove') {
    const uTruth = undoTruth(s, frame);
    return (
      <StackStage
        lamp={{ height: uTruth.stageAside === 'kept' ? 0.42 : 0.24 }}
        ember={[0, 0, 0]}
        coolTop
        aside={uTruth.stageAside}
        asideLabel={uTruth.labelAsOriginal ? t('stage.yourOriginal') : t('stage.yourBackup')}
      />
    );
  }
  // Error / stopped screen: fire goes out
  if (s.failure?.at === (s.flow === 'undo' ? 2 : 1) && !s.failure.wrote) {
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
  const errorProvedOriginal = hasConfirmedErrorBackup && proveOrig && !s.backup?.bootWasPatched;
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
  // the panel reconnected while only Kiln's loader runs in it: none of the frame's words for its own restarts are true yet
  const asks = { ...frame.asks, reconnect: { title: frame.asks.fastboot.title, body: t('ask.reconnected'), pick: frame.felPick } };
  const lock = s.screen === 'firing' || s.screen === 'error' ? t('wizard.lock.writing', { the }) : t('wizard.lock', { the });
  const currentPath = typeof window !== 'undefined' ? window.location.pathname : undefined;
  const support = useInstallSupport(frame.id, currentPath);
  const unsupported = chip?.kind === 'bad'
    || (!session.simulated && support !== undefined && !support.canInstall);
  if (unsupported) {
    const isUndo = s.flow === 'undo' || (typeof window !== 'undefined' && window.location.pathname.startsWith(`${base}/undo`));
    return (
      <WizardReadingGuide
        frame={frame}
        base={base}
        undo={isUndo}
        support={support}
      />
    );
  }
  const stage = wizardStage(s, frame, false, connectShowsRecovery, t, session.standard.touch);
  const isConnectHowto = !s.wrongFrame && s.screen === 'connect' && connectShowsRecovery;
  const foundHandoff = !s.wrongFrame && (isFoundState(s, Boolean(frame.recipe.fel.writes)) || (s.flow === 'install' && s.heard !== undefined));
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
      chip={s.ask || (s.heard !== undefined && s.heard !== 'talking') ? { kind: 'work', text: t('wizard.yourTurn') } : chip}
      stage={stage}
      howto={isConnectHowto}
      href={status(s) === 'idle' ? (r) => base + ROUTES[r] + (session.simulated && typeof location !== 'undefined' ? location.search : '') : undefined}
    >
      {s.wrongFrame ? (
          <WrongFrameScreen
            detected={s.wrongFrame}
            expectedName={frame.name}
            onSwitch={() => { session.close(); }}
            onDismiss={() => { session.dismissWrongFrame(); }}
            onHome={() => { session.dismissWrongFrame(); }}
          />
        )
        : s.samePanel ? <SamePanelScreen ask={s.samePanel} session={session} base={base} />
        : s.needsInstall ? <NeedsInstallScreen s={s} session={session} />
        : s.screen === 'connect' ? <Connect {...p} base={base} onShowRecovery={setConnectShowsRecovery} />
        : s.screen === 'firing' ? <Firing {...p} />
        : s.screen === 'setup' ? <SetUp {...sp} base={base} power={frame.power?.before} radio={!!frame.restoresControllerFirmwareOnRemoval} />
        : s.screen === 'done' ? <Done {...sp} proveOriginal={canProveOriginal(frame)} radioSkipped={frame.undo.controllerSkipped}>
          {s.flow === 'undo' && frame.recipe.backup.erasesStorage && <StorageCopy session={session} />}
        </Done>
        : s.screen === 'undo' ? <Undo {...p} />
        : s.screen === 'undo-remove' ? <UndoRemove {...p} />
        : <Failure s={s} session={session} help={frame.help} frame={frame} base={base} />}
      <YourTurn s={s} session={session} asks={asks} the={frame.the} frame={frame} />
      <p className="visually-hidden" aria-live="polite">{announce(t, tx, s, s.ask && { title: askTitle(t, s.ask.kind, asks, the), pick: asks[s.ask.kind].pick }, milestones(s, frame.short, !!frame.recipe.fel.writes, canProveOriginal(frame)).at(-1), sp.frame.silent, frame, session.canUndo, s.failure?.startOver === 'maskrom' && reportAvailability(session, s.flow).enabled)}</p>
    </Shell>
  );
}
