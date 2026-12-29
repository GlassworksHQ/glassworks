'use client';
import * as Dialog from '@radix-ui/react-dialog';
import { useEffect, useRef, useState } from 'react';
import { useKilnT } from '../i18n/kiln';
import type { StandardSession } from '../standard/session';
import type { Failure } from '../wizard/state';
import { diagnosisReport, type Diagnosis, type StartupScreen } from '../wizard/diagnosis';
import { CopyReport, ReportPreview } from './CopyReport';
import { ReceiptPanel } from './Receipt';
import { gatherService } from './gatherService';
import { HandoffError, newTicket, previewFacts, remember, submit, type Receipt, type Ticket } from './handoff';
import sheet from '../components/DialogSheet.module.css';
import x from './handoff.module.css';
import './report.css';

interface Props {
  session: StandardSession;
  failure: Failure;
  screen?: StartupScreen;
  primary?: boolean;
  localOnly?: boolean;
}
// Returning to the same failure reopens its receipt, not a second form. Discard with the attempt.
const deliveries = new WeakMap<Failure, { ticket: Ticket; confirmed?: boolean }>();

function Review({ session, failure, screen, diagnosis, enabled }: Props & { diagnosis: Diagnosis; enabled: boolean }) {
  const t = useKilnT();
  const [delivery, setDelivery] = useState<{ ticket: Ticket; confirmed?: boolean; receipt?: Receipt } | undefined>(() =>
    deliveries.get(failure),
  );
  const [note, setNote] = useState('');
  const [contact, setContact] = useState('');
  const [busy, setBusy] = useState(false);
  const [status, setStatus] = useState<number>();
  const op = useRef<AbortController | null>(null);
  const frame = session.standard.id;
  const [source] = useState(() => (enabled ? session.reportEvidence : undefined));
  const preview = enabled ? previewFacts(frame, diagnosis, screen, source, note, contact) : undefined;
  const report = preview ?? diagnosisReport(frame, diagnosis, screen);
  useEffect(
    () => () => {
      op.current?.abort();
    },
    [],
  );

  async function send() {
    if (!preview || op.current) return;
    const controller = new AbortController();
    op.current = controller;
    setBusy(true);
    setStatus(undefined);
    try {
      const ticket = delivery?.ticket ?? (await newTicket(preview.facts, source));
      if (controller.signal.aborted) return;
      deliveries.set(failure, { ticket });
      setDelivery({ ticket });
      const receipt = await submit(ticket, controller.signal, preview.facts);
      const saved = { ticket: { ...ticket, expires: receipt.expires }, confirmed: true };
      remember(saved.ticket);
      deliveries.set(failure, saved);
      setDelivery({ ...saved, receipt });
    } catch (e) {
      if (!controller.signal.aborted) setStatus(e instanceof HandoffError ? e.status : 0);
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
          <ReportPreview title={report.title} body={report.body} />
          {preview && (
            <>
              <details className={x.optional}>
                <summary>{t('handoff.optional')}</summary>
                <label>
                  {t('handoff.note')}
                  <textarea
                    className="input"
                    rows={2}
                    maxLength={600}
                    disabled={busy}
                    value={note}
                    onChange={(e) => {
                      setNote(e.target.value);
                    }}
                  />
                </label>
                <label>
                  {t('handoff.contact')}
                  <input
                    className="input"
                    autoComplete="off"
                    maxLength={120}
                    disabled={busy}
                    value={contact}
                    onChange={(e) => {
                      setContact(e.target.value);
                    }}
                  />
                </label>
                <p className="small">{t('handoff.noSecrets')}</p>
              </details>
              {preview.facts.note && (
                <p className={x.note}>
                  {t('handoff.note')} · {preview.facts.note}
                </p>
              )}
              {preview.facts.contact && (
                <p className={x.note}>
                  {t('handoff.contact')} · {preview.facts.contact}
                </p>
              )}
              <p className="small">{t('handoff.privacy')}</p>
              {status !== undefined && (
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
                disabled={busy}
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

export function CheckDetails(props: Props) {
  const t = useKilnT();
  const { failure, primary, session, localOnly } = props;
  const service = gatherService();
  const enabled = !!service && !localOnly && (!session.simulated || service.startsWith('http://127.0.0.1:'));
  const check = failure.at === 1 ? 'connectStopped' : failure.at === 2 ? 'installStopped' : 'setupStopped';
  const diagnosis = failure.diagnosis ?? { check };
  if (!enabled && !failure.diagnosis) return null;
  return (
    <Dialog.Root>
      <Dialog.Trigger className={primary ? 'btn ember' : 'link'}>
        {enabled ? t('handoff.trigger') : t('diagnosis.review')}
      </Dialog.Trigger>
      <Dialog.Portal>
        <Dialog.Overlay className="overlay" />
        <Dialog.Content className={'sheet report ' + sheet.sheet}>
          <Review {...props} diagnosis={diagnosis} enabled={enabled} />
        </Dialog.Content>
      </Dialog.Portal>
    </Dialog.Root>
  );
}
