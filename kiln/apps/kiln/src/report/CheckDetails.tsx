'use client';
import * as Dialog from '@radix-ui/react-dialog';
import { useEffect, useRef, useState } from 'react';
import { useLanguage } from '../i18n/I18n';
import { useKilnT } from '../i18n/kiln';
import type { StandardSession } from '../standard/session';
import type { Failure } from '../wizard/state';
import { diagnosisReport, type Diagnosis, type StartupScreen } from '../wizard/diagnosis';
import { CopyReport, ReportPreview } from './CopyReport';
import { LogReview } from './LogReview';
import { ContactField } from './ReportDialog';
import { ReceiptPanel } from './Receipt';
import { Note } from '../components/Kit';
import { gatherService, reportsEnabled } from './gatherService';
import {
  follow,
  HandoffError,
  hasAllowedReportMark,
  newTicket,
  previewFacts,
  remember,
  reportFieldProblems,
  submit,
  type Receipt,
  type Ticket,
} from './handoff';
import { kilnVersion } from './installs';
import { useOffers } from './offers';
import { useOfferPrivate, type Draft } from './privateInstead';
import { clientSystem } from './system';
import { stopFor, stopsInRow, type Stop } from './tries';
import sheet from '../components/DialogSheet.module.css';
import x from './handoff.module.css';
import './report.css';

interface Props {
  session: StandardSession;
  failure: Failure;
  screen?: StartupScreen;
  primary?: boolean;
  localOnly?: boolean;
  includeEvidence?: boolean;
  flow?: 'install' | 'undo';
  log?: readonly string[];
}
/** The longest note a private report takes. */
const NOTE_MAX = 600;
// The wizard, APK and image installers each own their failed attempt and dispose of it on retry.
const deliveries = new WeakMap<object, { ticket: Ticket; confirmed?: boolean }>();

interface ReviewProps {
  frame: string;
  failure: object;
  diagnosis: Diagnosis;
  enabled: boolean;
  includeEvidence?: boolean;
  flow?: 'install' | 'undo';
  log?: readonly string[];
  session?: StandardSession;
  screen?: StartupScreen;
  /** the measured stop this failure is, if it is one */
  stopped?: Stop;
}

/** Two stops in a row, so the report is offered in a card of its own: a third try alone may not help. */
const stoppedAgain = (frame: string, flow?: 'install' | 'undo') => flow !== 'undo' && stopsInRow(frame) >= 2;

function Review({ frame, session, failure, screen, diagnosis, enabled, includeEvidence = true, log, stopped, draft }: ReviewProps & { draft?: Draft }) {
  const t = useKilnT();
  const { lang } = useLanguage();
  const [delivery, setDelivery] = useState<{ ticket: Ticket; confirmed?: boolean; receipt?: Receipt } | undefined>(() =>
    deliveries.get(failure),
  );
  const [note, setNote] = useState(draft?.note ?? '');
  const [noteOpen, setNoteOpen] = useState(!!draft?.note);
  const [contact, setContact] = useState(draft?.contact ?? '');
  const [busy, setBusy] = useState(false);
  const [status, setStatus] = useState<number>();
  const [badFields, setBadFields] = useState<{ note?: boolean; contact?: boolean }>({});
  const op = useRef<AbortController | null>(null);
  const offers = useOffers(enabled && !delivery?.confirmed);
  const [source] = useState(() => (enabled && includeEvidence ? session?.reportEvidence : undefined));
  const [excerpt, setExcerpt] = useState('');
  // where this stop was, as the counts would say it; the person sees every line of it below
  const [stop] = useState(() => stopped && { ...stopped, system: clientSystem(), ...kilnVersion() });
  const fieldProblems = enabled ? reportFieldProblems(note, contact) : {};
  // only a draft from a public report can be over the field's own limit
  const noteLong = note.trim().length > NOTE_MAX;
  const hasFieldProblem = !!(fieldProblems.note || fieldProblems.contact) || noteLong;
  const preview = enabled
    ? previewFacts(
        frame,
        diagnosis,
        screen,
        source,
        fieldProblems.note ? '' : note,
        fieldProblems.contact ? '' : contact,
        excerpt,
        stop,
      )
    : undefined;
  const contactError = fieldProblems.contact || (status === 400 && badFields.contact) ? t('handoff.badContact') : undefined;
  const noteError = fieldProblems.note || (status === 400 && badFields.note) ? t('handoff.badNote') : noteLong ? t('report.problem.tooLong', { n: NOTE_MAX }) : undefined;
  const report = preview ?? diagnosisReport(frame, diagnosis, screen);
  useEffect(() => {
    if (noteError) setNoteOpen(true);
  }, [noteError]);
  useEffect(
    () => () => {
      op.current?.abort();
    },
    [],
  );

  async function send() {
    if (!preview || hasFieldProblem || op.current) return;
    const controller = new AbortController();
    op.current = controller;
    setBusy(true);
    setStatus(undefined);
    setBadFields({});
    try {
      const ticket = delivery?.ticket ?? (await newTicket(preview.facts, source));
      if (controller.signal.aborted) return;
      deliveries.set(failure, { ticket });
      setDelivery({ ticket });
      const receipt = await submit(ticket, controller.signal, preview.facts, offers, lang);
      const saved = { ticket: follow(ticket, receipt), confirmed: true };
      remember(saved.ticket);
      deliveries.set(failure, saved);
      setDelivery({ ...saved, receipt });
    } catch (e) {
      if (!controller.signal.aborted) {
        const code = e instanceof HandoffError ? e.status : 0;
        setStatus(code);
        if (e instanceof HandoffError && e.status === 400) {
          if (e.field === 'contact') setBadFields({ contact: true });
          else if (e.field === 'note') setBadFields({ note: true });
          else if (!e.field) {
            // An older Gather worker returns a bare 400 for tabs or joiner/direction marks: point at the field that has them.
            setBadFields({
              ...(hasAllowedReportMark(preview.facts.note) ? { note: true } : {}),
              ...(hasAllowedReportMark(preview.facts.contact) ? { contact: true } : {}),
            });
          }
        }
      }
    } finally {
      op.current = null;
      setBusy(false);
    }
  }

  return (
    <>
      <Dialog.Title asChild>
        <h3>{delivery?.confirmed ? t('handoff.receipt') : preview ? t('handoff.review') : t('diagnosis.preview')}</h3>
      </Dialog.Title>
      <Dialog.Description>{!preview ? t('diagnosis.privacy') : t('handoff.audience')}</Dialog.Description>
      {delivery?.confirmed ? (
        <ReceiptPanel ticket={delivery.ticket} initial={delivery.receipt} local={source} />
      ) : (
        <>
          {preview && stop && <p className="small">{t('handoff.english')}</p>}
          <ReportPreview title={report.title} body={report.body} />
          {preview && (
            <>
              <ContactField
                audience="private"
                mail={offers.mail}
                answers={offers.answers}
                value={contact}
                error={contactError}
                disabled={busy}
                onChange={(event) => {
                  setContact(event.target.value);
                  if (badFields.contact) {
                    const next = { ...badFields, contact: undefined };
                    setBadFields(next);
                    if (!next.note) setStatus(undefined);
                  }
                }}
              />
              {preview.facts.contact && preview.facts.contact !== contact.trim() && (
                <p className={x.note}>{t('handoff.contactPreview', { contact: preview.facts.contact })}</p>
              )}
              {!!log?.length && <LogReview log={log} busy={busy} included={!!excerpt} change={setExcerpt} />}
              <details
                className={x.optional}
                open={noteOpen}
                onToggle={(e) => {
                  setNoteOpen(e.currentTarget.open);
                }}
              >
                <summary>{t('handoff.optional')}</summary>
                <label>
                  {t('handoff.note')}
                  <textarea
                    className="input"
                    rows={2}
                    maxLength={NOTE_MAX}
                    disabled={busy}
                    value={note}
                    onChange={(e) => {
                      setNote(e.target.value);
                      if (badFields.note) {
                        const next = { ...badFields, note: undefined };
                        setBadFields(next);
                        if (!next.contact) setStatus(undefined);
                      }
                    }}
                  />
                </label>
                <p className="small">{t('handoff.noSecrets')}</p>
              </details>
              {noteError && (
                <p role="alert" className="status err">
                  {noteError}
                </p>
              )}
              {preview.facts.note && (
                <p className={x.note}>
                  {t('handoff.note')} · {preview.facts.note}
                </p>
              )}
              <p className="small">
                {offers.week
                  ? excerpt ? t('handoff.log.privacyWeek') : t('handoff.privacyWeek')
                  : excerpt ? t('handoff.log.privacy') : t('handoff.privacy')}
              </p>
              {status !== undefined && !contactError && !noteError && (
                <p role="alert" className="status err">
                  {status === 429 ? t('handoff.later') : t('handoff.error')}
                </p>
              )}
            </>
          )}
          <div className="report-foot">
            {preview && (
              <button
                className="btn ember"
                disabled={busy || hasFieldProblem}
                onClick={() => {
                  void send();
                }}
              >
                {busy ? t('handoff.sending') : t('handoff.send')}
              </button>
            )}
            <CopyReport title={report.title} body={report.body} primary={!preview} />
            <Dialog.Close className="link">{t('common.close')}</Dialog.Close>
          </div>
        </>
      )}
      {delivery?.confirmed && <Dialog.Close className="link">{t('common.close')}</Dialog.Close>}
    </>
  );
}

export function reportAvailability(session: StandardSession, flow?: Props['flow'], localOnly = false) {
  const enabled = !localOnly && reportsEnabled(session);
  return { enabled, card: enabled && stoppedAgain(session.standard.id, flow) };
}

/** `again`: the card after a second stop; without it, nothing where the card already is. */
export function CheckDetails({ again = false, ...props }: Props & { again?: boolean }) {
  const { failure, session, localOnly, flow } = props;
  const { enabled, card } = reportAvailability(session, flow, localOnly);
  const check =
    flow === 'undo'
      ? 'undoStopped'
      : failure.at === 1
        ? 'connectStopped'
        : failure.at === 2
          ? 'installStopped'
          : 'setupStopped';
  const diagnosis: Diagnosis = failure.diagnosis ?? { check };
  if (!enabled && !failure.diagnosis) return null;
  if (!props.primary && again !== card) return null;
  return <ReportButton {...props} frame={session.standard.id} diagnosis={diagnosis} enabled={enabled} card={again} stopped={flow === 'undo' ? undefined : stopFor(failure)} />;
}

/** Flows without a wizard backup can submit the same private report, without any file capability. */
export function StoppedInstall({ frame, log, stopped, again = false }: { frame: string; log: readonly string[]; stopped?: Stop; again?: boolean }) {
  const service = gatherService();
  if (!service || (service.startsWith('https:') && new URLSearchParams(location.search).has('demo'))) return null;
  if (again !== stoppedAgain(frame)) return null;
  return <ReportButton frame={frame} failure={log} log={log} diagnosis={{ check: 'installStopped' }} enabled card={again} stopped={stopped} />;
}

function ReportButton({ primary, card, ...props }: ReviewProps & { primary?: boolean; card?: boolean }) {
  const t = useKilnT();
  const [open, setOpen] = useState(false);
  const [draft, setDraft] = useState<Draft>();
  useOfferPrivate(() => props.enabled && !deliveries.get(props.failure)?.confirmed, (d) => { setDraft(d); setOpen(true); });
  return (
    <Dialog.Root open={open} onOpenChange={(o) => { if (!o) setDraft(undefined); setOpen(o); }}>
      {card ? (
        <Note
          tone="info"
          title={t('handoff.again.title')}
          action={<Dialog.Trigger className={primary ? 'btn ember' : 'btn ghost'}>{t('handoff.again.open')}</Dialog.Trigger>}
        >
          {t('handoff.again.body')}
        </Note>
      ) : (
        <Dialog.Trigger className={primary ? 'btn ember' : 'link'}>
          {props.enabled ? t('handoff.trigger') : t('diagnosis.review')}
        </Dialog.Trigger>
      )}
      <Dialog.Portal>
        <Dialog.Overlay className="overlay" />
        <Dialog.Content className={'sheet report ' + sheet.sheet}>
          <Review {...props} draft={draft} />
        </Dialog.Content>
      </Dialog.Portal>
    </Dialog.Root>
  );
}
