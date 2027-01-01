'use client';
// The one report form, from every step of Kiln: a problem, a stopped install, or how it went. It goes to Gather, privately.
// Kiln fills in what it knows, the person adds their own words, and the whole report is shown before anything is sent.
// Without Gather, and for anyone who'd rather, GitHub's own form opens with the same.
import * as Dialog from '@radix-ui/react-dialog';
import { useEffect, useRef, useState, type ReactNode } from 'react';
import { grades, systemKinds } from '../../../../../gather/worker/public/kiln-report.mjs';
import { BackButton } from '../components/Nav';
import { useLanguage } from '../i18n/I18n';
import { useKilnT } from '../i18n/kiln';
import type { StartupScreen } from '../wizard/diagnosis';
import type { BootEvidence } from './bootEvidence';
import { ContactField, Field } from './ContactField';
import { CopyReport, ReportPreview } from './CopyReport';
import { canReport } from './gatherService';
import { githubFor } from './githubInstead';
import {
  follow,
  HandoffError,
  hasAllowedReportMark,
  newTicket,
  previewFacts,
  remember,
  reportFieldProblems,
  submit,
  type About,
  type DeviceFacts,
  type More,
  type Receipt,
  type ReportFacts,
  type Ticket,
} from './handoff';
import { kilnVersion } from './installs';
import { LogReview } from './LogReview';
import { useOffers } from './offers';
import { ReceiptPanel } from './Receipt';
import { SheetScroll } from './SheetScroll';
import { clientSystem } from './system';
import type { Stop } from './tries';
import sheet from '../components/DialogSheet.module.css';
import x from './handoff.module.css';
import './report.css';

/** What a report is about, before the person says anything. */
export interface Subject extends Omit<More, 'device'> {
  frame: string;
  /** The failure on this screen. Without one it's a problem in the person's own words, or with `asks` how it went. */
  about?: About;
  asks?: boolean;
  /** Whether it worked, when that is known already. */
  worked?: boolean;
  /** What a sent report is remembered by while this screen is there, so it opens its receipt. */
  failure?: object;
  /** The measured stop this failure is, if it is one. */
  stopped?: Stop;
  screen?: StartupScreen;
  source?: BootEvidence;
  log?: readonly string[];
  device?: DeviceFacts;
  /** What is in the person's field already. */
  note?: string;
}

type Delivery = { ticket: Ticket; receipt?: Receipt; confirmed?: boolean };
// The wizard, APK and image installers each own their failed attempt and dispose of it on retry.
const deliveries = new WeakMap<object, Delivery>();
type Typed = Pick<DeviceFacts, 'model' | 'android' | 'app' | 'os' | 'rom' | 'clarity'>;

/** What Kiln read of the device, to correct or complete. */
function DeviceFields({ device, change, busy }: { device: Typed; change: (d: Typed) => void; busy: boolean }) {
  const t = useKilnT();
  const input = (name: 'model' | 'android' | 'app' | 'rom', max: number, placeholder?: string) => (id: string) => (
    <input id={id} className="input" value={device[name] ?? ''} maxLength={max} placeholder={placeholder} disabled={busy} autoComplete="off" onChange={(e) => { change({ ...device, [name]: e.target.value }); }} />
  );
  return (
    <fieldset>
      <legend>{t('report.read')}</legend>
      <div className="fields">
        <Field label={t('report.field.model')}>{input('model', 100)}</Field>
        <Field label={t('report.field.android')}>{input('android', 40)}</Field>
        <Field label={t('report.field.appVersion')}>{input('app', 40, '0.2.0')}</Field>
        <Field label={t('report.field.clarity')}>{(id) => (
          <select id={id} className="select" value={device.clarity ?? ''} disabled={busy} onChange={(e) => { change({ ...device, clarity: e.target.value || undefined }); }}>
            <option value="">{t('report.noClarity')}</option>
            {grades.map((grade) => <option key={grade} value={grade}>{grade}</option>)}
          </select>
        )}</Field>
        <Field label={t('report.field.osKind')}>{(id) => (
          <select id={id} className="select" value={device.os ?? ''} disabled={busy} onChange={(e) => { change({ ...device, os: (e.target.value || undefined) as Typed['os'] }); }}>
            <option value="">{t('report.pick')}</option>
            {Object.keys(systemKinds).map((kind) => <option key={kind} value={kind}>{t(`report.os.${kind}`)}</option>)}
          </select>
        )}</Field>
        {device.os === 'custom' && <Field label={t('report.field.customOs')}>{input('rom', 100, t('report.placeholder.customOs'))}</Field>}
      </div>
    </fieldset>
  );
}

/** "Did it work?" */
function Worked({ value, missing, change }: { value?: boolean; missing: boolean; change: (v: boolean) => void }) {
  const t = useKilnT();
  return (
    <fieldset className="report-worked">
      <legend>{t('report.worked')}</legend>
      {([true, false] as const).map((answer) => (
        <label key={String(answer)}>
          <input type="radio" name="worked" checked={value === answer} onChange={() => { change(answer); }} />
          {answer ? t('report.worked.yes') : t('report.worked.no')}
        </label>
      ))}
      {missing && <span className="status err" role="alert">{t('report.worked.missing')}</span>}
    </fieldset>
  );
}

export function ReportSheet({ subject, start = 'form' }: { subject: Subject; start?: 'form' | 'preview' }) {
  const t = useKilnT();
  const { lang } = useLanguage();
  const [delivery, setDelivery] = useState<Delivery | undefined>(() => subject.failure && deliveries.get(subject.failure));
  const [stage, setStage] = useState(start);
  const [works, setWorks] = useState(subject.worked);
  const [note, setNote] = useState(subject.note ?? '');
  const [contact, setContact] = useState('');
  const [device, setDevice] = useState<Typed>(subject.device ?? {});
  const [excerpt, setExcerpt] = useState('');
  const [tried, setTried] = useState(false);
  const [busy, setBusy] = useState(false);
  const [status, setStatus] = useState<number>();
  const [refused, setRefused] = useState<{ note?: boolean; contact?: boolean }>({});
  const op = useRef<AbortController | null>(null);
  const title = useRef<HTMLHeadingElement>(null);
  const form = useRef<HTMLFormElement>(null);
  const shown = useRef(false);
  const [enabled] = useState(canReport);
  const offers = useOffers(enabled && !delivery?.confirmed);
  // Where this was, as the counts would say it. The person sees every line of it before it's sent.
  const [stop] = useState<ReportFacts['stop']>(() => ({ ...subject.stopped, system: clientSystem(), ...kilnVersion() }));

  const about: About = subject.about ?? { check: subject.asks && works ? 'works' : 'problem' };
  const needed = about.check === 'problem';
  const wrong = reportFieldProblems(note, contact);
  const problem = needed && (!subject.asks || works === false);
  const noteError = wrong.note || refused.note ? t('handoff.badNote') : tried && problem && !note.trim() ? t('problem.missing') : undefined;
  const contactError = wrong.contact || refused.contact ? t('handoff.badContact') : undefined;
  const ready = !(wrong.note || wrong.contact || (subject.asks && works === undefined) || (problem && !note.trim()));
  const preview = ready
    ? previewFacts(subject.frame, about, subject.screen, subject.source, note, contact, excerpt, stop, {
        where: subject.where, browser: subject.browser, summary: subject.summary, device: subject.device && { ...subject.device, ...device, os: device.os, rom: device.rom },
      })
    : undefined;
  const github = githubFor(subject, { note, works, device });

  useEffect(() => () => { op.current?.abort(); }, []);
  // What was pressed is gone with its page, so the next one's heading gets the focus and is read out.
  useEffect(() => {
    if (shown.current) {
      title.current?.focus();
    }
    shown.current = true;
  }, [stage, delivery?.confirmed]);

  function review() {
    setTried(true);
    if (preview) { setStage('preview'); return; }
    requestAnimationFrame(() => form.current?.querySelector<HTMLElement>('[aria-invalid="true"], .report-worked:has([role="alert"]) input')?.focus());
  }

  async function send() {
    if (!preview || op.current) return;
    const controller = new AbortController();
    op.current = controller;
    setBusy(true);
    setStatus(undefined);
    const deliver = async (ticket: Ticket) => {
      if (controller.signal.aborted) return;
      // Kept before it's sent: if no answer comes, the next try is the same report.
      setDelivery({ ticket });
      if (subject.failure) deliveries.set(subject.failure, { ticket });
      const receipt = await submit(ticket, controller.signal, preview.facts, offers, lang);
      const sent = { ticket: follow(ticket, receipt), receipt, confirmed: true };
      remember(sent.ticket);
      if (subject.failure) deliveries.set(subject.failure, { ticket: sent.ticket, confirmed: true });
      setDelivery(sent);
    };
    const fresh = () => newTicket(preview.facts, subject.source);
    try {
      await deliver(delivery?.ticket ?? (await fresh())).catch(async (e: unknown) => {
        // Another report has the same short name. That comes from the key, so a new key gives a new one.
        if (!(e instanceof HandoffError && e.field === 'reference')) throw e;
        await deliver(await fresh());
      });
    } catch (e) {
      if (controller.signal.aborted) return;
      const code = e instanceof HandoffError ? e.status : 0;
      // A bare 400 is an older Gather's word for tabs or joiner and direction marks: the field that has them.
      const field = (name: 'note' | 'contact') => code === 400 && e instanceof HandoffError && (e.field ? e.field === name : hasAllowedReportMark(preview.facts[name]));
      const bad = { note: field('note'), contact: field('contact') };
      if (bad.note || bad.contact) { setRefused(bad); setStage('form'); } else setStatus(code);
    } finally {
      if (op.current === controller) op.current = null;
      setBusy(false);
    }
  }

  const heading = (text: string) => <Dialog.Title asChild><h3 ref={title} tabIndex={-1}>{text}</h3></Dialog.Title>;
  const onGitHub = (className: string, text: string) => <a className={className} href={github.url} target="_blank" rel="noreferrer">{text}</a>;

  if (delivery?.confirmed)
    return (
      <>
        {heading(t('handoff.receipt'))}
        <Dialog.Description>{t('handoff.receipt.next')}</Dialog.Description>
        <ReceiptPanel ticket={delivery.ticket} initial={delivery.receipt} local={subject.source} close={<Dialog.Close className="link">{t('common.close')}</Dialog.Close>} />
      </>
    );

  if (stage === 'preview' && preview)
    return (
      <>
        {heading(t('handoff.review'))}
        <SheetScroll>
          <Dialog.Description>{enabled ? t('handoff.english') : t('report.preview.off')}</Dialog.Description>
          <div className="report-parts">
            <ReportPreview title={preview.title} body={preview.body} />
            {preview.facts.excerpt && <div className={x.logBox}><h4>{t('handoff.log.title')}</h4><pre className={x.logText}>{preview.facts.excerpt.text}</pre></div>}
            {preview.facts.note && <p className="said"><b>{t('handoff.note')}</b>{preview.facts.note}</p>}
            {preview.facts.contact && <p className="said"><b>{t('handoff.contact')}</b>{preview.facts.contact}</p>}
          </div>
          {enabled && (
            <p className="small">
              {offers.month ? t('handoff.privacyMonth') : t('handoff.privacy')}
            </p>
          )}
          {github.cut && (!enabled || status !== undefined) && <p className="small" role="note">{t('report.cutCopy')}</p>}
          <div className="report-more">
            <CopyReport title={preview.title} body={[preview.body, preview.facts.note].filter(Boolean).join('\n\n')} />
            {enabled && onGitHub('link', t('report.githubInstead'))}
          </div>
        </SheetScroll>
        {/* beside the button that was pressed, never out of sight */}
        {status !== undefined && <p role="alert" className="status err">{status === 429 ? t('handoff.later') : t('handoff.error')}</p>}
        <div className="report-foot">
          {enabled
            // what is promised above is what is asked for, so it waits for the answer to that
            ? <button type="button" className="btn ember" disabled={busy || !offers.asked} onClick={() => { void send(); }}>{busy ? t('handoff.sending') : t('handoff.send')}</button>
            : onGitHub('btn ember', t('report.github'))}
          <BackButton go={{ run: () => { if (!busy) setStage('form'); } }} label={t('report.edit')} />
        </div>
      </>
    );

  return (
    <>
      {heading(subject.asks ? t('report.title') : t('problem.title'))}
      <form ref={form} className="sheet-form" noValidate onSubmit={(e) => { e.preventDefault(); review(); }}>
        <SheetScroll>
          <Dialog.Description>{subject.asks ? t('report.lede') : t('problem.description')}</Dialog.Description>
          <div className="report-form">
            {subject.summary && <p className="small">{t(`problem.diagnostic.${subject.summary}`)}</p>}
            {subject.asks && <Worked value={works} missing={tried && works === undefined} change={setWorks} />}
            <Field label={problem ? t('problem.what') : t('report.note')} error={noteError}>{(id) => (
              <textarea id={id} className="input" data-first={!subject.asks || undefined} rows={4} value={note} maxLength={4000} aria-invalid={!!noteError || undefined} placeholder={t('problem.placeholder')} onChange={(e) => {
                setNote(e.target.value);
                setRefused((r) => ({ ...r, note: undefined }));
              }} />
            )}</Field>
            <p className="small">{t('handoff.noSecrets')}</p>
            {subject.asks && <DeviceFields device={device} change={setDevice} busy={busy} />}
            <ContactField mail={offers.mail} answers={offers.answers} value={contact} error={contactError} onChange={(e) => {
              setContact(e.target.value);
              setRefused((r) => ({ ...r, contact: undefined }));
            }} />
            {enabled && !!subject.log?.length && <LogReview log={subject.log} busy={busy} included={!!excerpt} change={setExcerpt} />}
            <div className="report-more">{onGitHub('link', t('report.githubInstead'))}</div>
          </div>
        </SheetScroll>
        <div className="report-foot">
          <button type="submit" className="btn ember">{t('report.preview')}</button>
          <Dialog.Close className="link">{t('ask.notNow')}</Dialog.Close>
        </div>
      </form>
    </>
  );
}

/** A button and the form it opens. `subject` is read as it opens, so it is what Kiln knows then. */
export function ReportTrigger({ subject, start, className, children }: { subject: () => Subject; start?: 'form' | 'preview'; className: string; children: ReactNode }) {
  const [about, setAbout] = useState<Subject | undefined>(() => (start ? subject() : undefined));
  return (
    <Dialog.Root open={!!about} onOpenChange={(open) => { setAbout(open ? subject() : undefined); }}>
      <Dialog.Trigger className={className}>{children}</Dialog.Trigger>
      <Dialog.Portal>
        <Dialog.Overlay className="overlay" />
        {/* the person's part first: what Kiln read is already there */}
        <Dialog.Content className={`sheet report fixed-foot ${sheet.sheet}`} onOpenAutoFocus={(e) => {
          const first = (e.currentTarget as HTMLElement | null)?.querySelector<HTMLElement>('[data-first]');
          if (first) { e.preventDefault(); first.focus(); }
        }}>
          {about && <ReportSheet subject={about} start={start} />}
        </Dialog.Content>
      </Dialog.Portal>
    </Dialog.Root>
  );
}
