'use client';
// The report after a stop. "Report a problem" opens the one form (ReportForm.tsx) with what Kiln knows of it (useStop), and
// a second stop in a row, or one that needs us, offers it where the person looks first.
import { Note } from '../components/Kit';
import { useKilnT } from '../i18n/kiln';
import type { StandardSession } from '../standard/session';
import type { Diagnosis, StartupScreen } from '../wizard/diagnosis';
import type { Failure } from '../wizard/state';
import { canReport, reportsEnabled } from './gatherService';
import { ReportTrigger, type Subject } from './ReportForm';
import { useStopHere } from './stopHere';
import { stopFor, stopsInRow, type Stop } from './tries';

type Flow = 'install' | 'undo';
interface Props {
  session: StandardSession;
  failure: Failure;
  screen?: StartupScreen;
  flow?: Flow;
  log?: readonly string[];
}

/** Two stops in a row, so the report is offered in a card of its own: a third try alone may not help. */
const stoppedAgain = (frame: string, flow?: Flow) => flow !== 'undo' && stopsInRow(frame) >= 2;

export function reportAvailability(session: StandardSession, flow?: Flow) {
  const enabled = reportsEnabled(session);
  return { enabled, card: enabled && stoppedAgain(session.standard.id, flow) };
}

function subjectOf({ session, failure, screen, flow, log }: Props): Subject {
  const check = flow === 'undo' ? 'undoStopped' : failure.at === 1 ? 'connectStopped' : failure.at === 2 ? 'installStopped' : 'setupStopped';
  const about: Diagnosis = failure.diagnosis ?? { check };
  return {
    frame: session.standard.id,
    about,
    failure,
    ...(failure.partitions && { found: failure.partitions }),
    log,
    screen,
    source: flow === 'install' && reportsEnabled(session) ? session.reportEvidence : undefined,
    stopped: flow === 'undo' ? undefined : stopFor(failure),
  };
}

/** This screen's "Report a problem" is about this failure. One that must not be reported yet says nothing of it. */
export function useStop(props: Props, unless = false) {
  useStopHere(unless ? undefined : () => subjectOf(props));
}

function Again({ subject, primary }: { subject: () => Subject; primary?: boolean }) {
  const t = useKilnT();
  return (
    <Note tone="info" title={t('handoff.again.title')} action={<ReportTrigger className={primary ? 'btn ember' : 'btn ghost'} subject={subject}>{t('handoff.again.open')}</ReportTrigger>}>
      {t('handoff.again.body')}
    </Note>
  );
}
/** The card after a second stop. `primary`: another try is no better than this. */
export function StoppedAgain({ primary, ...props }: Props & { primary?: boolean }) {
  return reportAvailability(props.session, props.flow).card ? <Again primary={primary} subject={() => subjectOf(props)} /> : null;
}
/** The report as what to do next, for a stop that only a change of ours can help. */
export function ReportStop(props: Props) {
  const t = useKilnT();
  return <ReportTrigger className="btn ember" subject={() => subjectOf(props)}>{t('problem.title')}</ReportTrigger>;
}

/** The same for the flows without a wizard, without any file capability: the card after a second stop. */
export function StoppedInstall({ frame, log, stopped, device }: { frame: string; log: readonly string[]; stopped?: Stop; device?: Subject['device'] }) {
  const subject = (): Subject => ({ frame, about: { check: 'installStopped' }, failure: log, log, stopped, device });
  useStopHere(subject);
  return canReport() && stoppedAgain(frame) ? <Again subject={subject} /> : null;
}
