'use client';
// The wizard for one frame: the shell, the screen for the current state, the "your turn" sheet, and
// live announcements. The routes are useRouteSync's; the leave-page warning and the wake lock are
// LeaveGuard's (root layout), so they hold on every route.
import { useDisplayFrame } from '../i18n/frameNames';
import { useEffect, useSyncExternalStore } from 'react';
import { wizardDiagnostic } from '../report/sessionDiagnostic';
import type { BenchDetails } from '../report/progress';
import { Shell, useBrowserChip } from '../components/Shell';
import { WrongFrameDialog } from '../components/WrongFrameDialog';
import type { KilnFrame } from '@glassworks/kiln-core';
import { useText } from '../i18n/I18n';
import { useKilnT } from '../i18n/kiln';
import { Browser, Connect, Done, Failure, Firing, SetUp, Undo, UndoRemove, YourTurn } from './screens';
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
/** The live line. [silent]: the same display frame's words Done shows (`sp.frame.silent`), so both say one word. */
export function announce(t: T, tx: Tx, s: WizardState, ask?: { title: string; pick: string }, milestone?: { text: string; done: boolean }, silent?: Record<string, SilentWords>): string {
  if (s.ask && ask) return t('wizard.announce.ask', { title: ask.title, pick: ask.pick });
  if (s.screen === 'firing') {
    if (!milestone) return '';
    return milestone.done ? t('wizard.announce.stepDone', { step: tx(milestone.text) }) : t('wizard.announce.step', { step: tx(milestone.text) });
  }
  if (s.screen === 'error') return t('wizard.announce.error', { title: tx(s.failure?.title ?? ''), body: tx(s.failure?.body ?? '') });
  // the Silent updates read-back lands after Done opens: its word changes the text, so it is read out too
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

export function Wizard({ session, frame: source, base }: { session: Session; frame: KilnFrame; base: string }) {
  const frame = useDisplayFrame(source);
  const s = useSyncExternalStore(session.store.subscribe, session.store.get, session.store.get);
  const chip = useBrowserChip();
  const t = useKilnT();
  const tx = useText();
  const bench = benchOf(s);

  useEffect(() => {
    document.title = s.ask ? t('wizard.title.ask', { name: frame.name }) : t('wizard.title', { name: frame.name });
  }, [s.ask, frame, t]);

  const p = { s, session, frame };
  const sp = { s, session, frame: useDisplayFrame(session.standard) };
  const the = frame.the ?? `the ${frame.short}`;
  const lock = s.screen === 'firing' || s.screen === 'error' ? t('wizard.lock.writing', { the }) : t('wizard.lock', { the });
  const unsupported = chip?.kind === 'bad';
  return (
    <Shell bench={bench} diagnostic={wizardDiagnostic(s)} steps={wizardNav(s, session)} lock={lock} level={stackLevel(s)} error={s.screen === 'error'} chip={s.ask ? { kind: 'work', text: t('wizard.yourTurn') } : chip}
      href={status(s) === 'idle' ? (r) => base + ROUTES[r] + (session.simulated && typeof location !== 'undefined' ? location.search : '') : undefined}>
      {unsupported ? <Browser />
        : s.screen === 'connect' ? <Connect {...p} />
        : s.screen === 'firing' ? <Firing {...p} />
        : s.screen === 'setup' ? <SetUp {...sp} />
        : s.screen === 'done' ? <Done {...sp} />
        : s.screen === 'undo' ? <Undo {...p} />
        : s.screen === 'undo-remove' ? <UndoRemove {...p} />
        : <Failure s={s} session={session} help={frame.help} frame={frame} />}
      <YourTurn s={s} session={session} asks={frame.asks} />
      <WrongFrameDialog
        detected={s.wrongFrame}
        expectedName={frame.name}
        onSwitch={() => { session.close(); }}
        onDismiss={() => { session.dismissWrongFrame(); }}
      />
      <p className="visually-hidden" aria-live="polite">{announce(t, tx, s, s.ask && frame.asks[s.ask.kind], milestones(s, frame.short, !!frame.recipe.fel.writes).at(-1), sp.frame.silent)}</p>
    </Shell>
  );
}
