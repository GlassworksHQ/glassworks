'use client';
// The one report form, from every step of Kiln: a problem, a stopped install, or how it went. It goes to Gather, privately.
// Kiln fills in what it knows, the person adds their own words, and the whole report is shown before anything is sent.
// Without Gather, and for anyone who'd rather, GitHub's own form opens instead. That is public, so it has a page of its own that
// says so and shows what goes there, and a page without Gather never calls a report private.
import * as Dialog from '@radix-ui/react-dialog';
import { useEffect, useRef, useState, type ReactNode } from 'react';
import { grades, referenceOf, systemKinds } from '../../../../../gather/worker/public/kiln-report.mjs';
import { BackButton } from '../components/Nav';
import { useLanguage } from '../i18n/I18n';
import { useKilnT } from '../i18n/kiln';
import type { StartupScreen } from '../wizard/diagnosis';
import type { BootEvidence } from './bootEvidence';
import { ContactField, Field } from './ContactField';
import { CopyReport, FormPreview, IssuePreview, ReportPreview } from './CopyReport';
import { canReport } from './gatherService';
import { githubFor } from './githubInstead';
import {
  EarlierVersion,
  follow,
  HandoffError,
  hasAllowedReportMark,
  newTicket,
  previewFacts,
  publicPreview,
  remember,
  release,
  reportFieldProblems,
  foundText,
  roomFor,
  roomLeft,
  submit,
  tickets,
  wasDropped,
  wasForgotten,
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
  /** What Kiln found by itself. It's shown and sent apart from the person's own words. */
  found?: string;
}

type Delivery = { ticket: Ticket; receipt?: Receipt; confirmed?: boolean };
// The wizard, APK and image installers each own their failed attempt and dispose of it on retry.
const deliveries = new WeakMap<object, Delivery>();
/**
 * What somebody began to write, while this page is open: closing the form by accident loses nothing. Gone once it's sent, or
 * with "Not now". Never stored.
 */
interface Draft { works?: boolean; note: string; contact: string; device: Typed; lines?: string[]; excerpt: string; ticket?: Ticket }
export const drafts = new Map<object | string, Draft>();
const draftOf = (s: Subject) => s.failure ?? [s.asks ? 'works' : 'problem', s.frame, s.note].join(' ');
/** What was begun or sent from here before, without the key to a report that this browser was told to forget. */
function before(s: Subject): { draft?: Draft; delivery?: Delivery } {
  const draft = drafts.get(draftOf(s)), sent = s.failure && deliveries.get(s.failure);
  const ticket = sent?.ticket ?? draft?.ticket;
  if (!ticket || !wasForgotten(ticket.id)) return { draft, delivery: sent ?? (ticket && { ticket }) };
  if (s.failure) deliveries.delete(s.failure);
  drafts.delete(draftOf(s));
  return { draft: draft && !wasDropped(ticket.id) ? { ...draft, ticket: undefined } : undefined };
}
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
  const [{ draft, delivery: known }] = useState(() => before(subject));
  const [delivery, setDelivery] = useState(known);
  const [enabled] = useState(canReport);
  const [stage, setStage] = useState<'form' | 'preview' | 'public'>(start === 'preview' && !enabled ? 'public' : start);
  const [works, setWorks] = useState(draft?.works ?? subject.worked);
  const [note, setNote] = useState(draft?.note ?? subject.note ?? '');
  const [contact, setContact] = useState(draft?.contact ?? '');
  const [device, setDevice] = useState<Typed>(draft?.device ?? subject.device ?? {});
  const [lines, setLines] = useState(draft?.lines);
  const [excerpt, setExcerpt] = useState(draft?.excerpt ?? '');
  const [earlier, setEarlier] = useState<Delivery>();
  const [tried, setTried] = useState(false);
  const [busy, setBusy] = useState(false);
  const [status, setStatus] = useState<number>();
  const [refused, setRefused] = useState<{ note?: boolean; contact?: boolean }>({});
  const op = useRef<AbortController | null>(null);
  const title = useRef<HTMLHeadingElement>(null);
  const form = useRef<HTMLFormElement>(null);
  const shown = useRef(false);
  const offers = useOffers(enabled && !delivery?.confirmed);
  // Where this was, as the counts would say it. The person sees every line of it before it's sent.
  const [stop] = useState<ReportFacts['stop']>(() => ({ ...subject.stopped, system: clientSystem(), ...kilnVersion() }));

  const about: About = subject.about ?? { check: subject.asks && works ? 'works' : 'problem' };
  const needed = about.check === 'problem';
  const wrong = reportFieldProblems(note, contact);
  const problem = needed && (!subject.asks || works === false);
  const noteError = (enabled && wrong.note) || refused.note ? t('handoff.badNote') : tried && problem && !note.trim() ? t('problem.missing') : undefined;
  const contactError = wrong.contact || refused.contact ? t('handoff.badContact') : undefined;
  const ready = !(wrong.note || wrong.contact || (subject.asks && works === undefined) || (problem && !note.trim()));
  const preview = ready
    ? previewFacts(subject.frame, about, subject.screen, subject.source, note, contact, excerpt, stop, {
        found: subject.found, where: subject.where, browser: subject.browser, summary: subject.summary, // another model than Kiln recognized is no longer that device of our list
        device: subject.device && { ...subject.device, ...device, os: device.os, rom: device.rom, ...(device.model !== subject.device.model && { id: undefined }) },
      })
    : undefined;
  // Its key is made before it's sent, so the public part can show the report's real reference.
  const [next, setNext] = useState<{ ticket: Ticket; reference: string }>();
  const ticket = (!earlier && delivery?.ticket) || undefined;
  const facts = preview?.facts;
  const wants = stage === 'preview' && !!facts && !!offers.issues;
  useEffect(() => {
    if (!wants || (next && (!ticket || next.ticket === ticket) && next.ticket !== earlier?.ticket && next.ticket.frame === facts.frame)) return undefined;
    let live = true;
    void (ticket ? Promise.resolve(ticket) : newTicket(facts, subject.source)).then(async (made) => {
      const reference = await referenceOf(made.key);
      if (live) setNext({ ticket: made, reference });
    });
    return () => { live = false; };
  }, [wants, facts, ticket, earlier, next, subject]);
  const isPublic = wants && next ? publicPreview(facts, next.reference) : undefined;
  const found = foundText(subject.found), room = roomFor(subject.found), left = Math.max(0, Math.min(room - note.length, roomLeft(note, subject.found))); // what the field takes, and what the report has room for
  const github = githubFor(subject, { note, works, device });

  useEffect(() => {
    const key = draftOf(subject);
    if (delivery?.confirmed) drafts.delete(key);
    else if (note !== (subject.note ?? '') || contact || works !== subject.worked || excerpt || lines || device !== (subject.device ?? device) || delivery) drafts.set(key, { works, note, contact, device, lines, excerpt, ticket: delivery?.ticket });
    else drafts.delete(key); // all of it was taken back
  }, [subject, works, note, contact, device, lines, excerpt, delivery]);
  useEffect(() => () => { op.current?.abort(); }, []);
  // What was pressed is gone with its page, so the next one's heading gets the focus and is read out.
  useEffect(() => {
    if (shown.current) {
      title.current?.focus();
    }
    shown.current = true;
  }, [stage, delivery?.confirmed]);

  // Never nothing: whatever Kiln couldn't put together, it says so.
  const stuck = tried && ready && !preview;

  const answered = !(subject.asks && works === undefined) && !(problem && !note.trim());
  /** The page for GitHub needs their answer and nothing else. What only Gather refuses, as an emoji, can go there. */
  function toPublic() {
    setTried(true);
    if (answered) setStage('public'); else toFirstError();
  }
  function review() {
    if (!enabled) { toPublic(); return; }
    setTried(true);
    if (preview) { setStage('preview'); return; }
    toFirstError();
  }
  function toFirstError() {
    requestAnimationFrame(() => form.current?.querySelector<HTMLElement>('[aria-invalid="true"], .report-worked:has([role="alert"]) input')?.focus());
  }

  async function send() {
    if (!preview || op.current) return;
    const controller = new AbortController();
    op.current = controller;
    setBusy(true);
    setStatus(undefined);
    setEarlier(undefined);
    let ticketSent: Ticket | undefined;
    const deliver = async (ticket: Ticket, agreed: boolean) => {
      if (controller.signal.aborted) return;
      ticketSent = ticket;
      // Kept before it's sent: if no answer comes, the next try is the same report.
      setDelivery({ ticket });
      if (subject.failure) deliveries.set(subject.failure, { ticket });
      // And its key in this browser: if the form or the page is closed now, the report may still arrive.
      const sentBefore = tickets().some((known) => known.id === ticket.id);
      remember({ ...ticket, unsure: true });
      const receipt = await submit(ticket, controller.signal, preview.facts, offers, lang, agreed).catch((e: unknown) => {
        // A no is only about this try. If an earlier one got no answer, its report may be there, and this is the only key.
        if (e instanceof HandoffError && e.status >= 400 && e.status < 500 && (!sentBefore || e.status === 410)) release(ticket.id);
        throw e;
      });
      const sent = { ticket: follow(ticket, receipt), receipt, confirmed: true };
      if (!wasForgotten(ticket.id)) remember(sent.ticket);
      if (subject.failure) deliveries.set(subject.failure, { ticket: sent.ticket, confirmed: true });
      setDelivery(sent);
    };
    const fresh = () => newTicket(preview.facts, subject.source);
    try {
      // One that was forgotten in another tab meanwhile isn't sent again. This is a new report then, without a public part: the
      // person saw another reference there.
      const made = [ticket, next?.ticket].find((one) => one && !wasForgotten(one.id));
      await deliver(made ?? (await fresh()), !!isPublic && made === next?.ticket).catch(async (e: unknown) => {
        // Another report has the same short name. That comes from the key, so a new key gives a new one. The person didn't see
        // that one in the public part, so there is none.
        if (!(e instanceof HandoffError && e.field === 'reference')) throw e;
        await deliver(await fresh(), false);
      });
    } catch (e) {
      if (controller.signal.aborted) return;
      if (e instanceof EarlierVersion && ticketSent) {
        const first = { ticket: follow(ticketSent, e.receipt), receipt: e.receipt, confirmed: true };
        if (!wasForgotten(ticketSent.id)) remember(first.ticket);
        setEarlier(first);
        return;
      }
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
  const publicInstead = <button type="button" className="link" disabled={busy} onClick={toPublic}>{t('report.githubInstead')}</button>;
  const edit = <BackButton go={{ run: () => { if (!busy) setStage('form'); } }} label={t('report.edit')} />;

  if (delivery?.confirmed)
    return (
      <>
        {heading(t('handoff.receipt'))}
        <Dialog.Description>{t('handoff.receipt.next')}</Dialog.Description>
        <ReceiptPanel ticket={delivery.ticket} initial={delivery.receipt} local={subject.source} close={<Dialog.Close className="link">{t('common.close')}</Dialog.Close>} />
      </>
    );

  if (stage === 'public')
    return (
      <>
        {heading(t('handoff.public.title'))}
        <SheetScroll>
          <Dialog.Description>{t('report.public.body')}</Dialog.Description>
          <section className="report-parts"><FormPreview {...github.shown} /></section>
          {github.cut && <p className="small" role="note">{t('report.cutCopy')}</p>}
          <div className="report-more"><CopyReport {...github.full} /></div>
        </SheetScroll>
        <div className="report-foot">
          <a className="btn ember" href={github.url} target="_blank" rel="noreferrer">{t('report.github')}</a>
          {edit}
        </div>
      </>
    );

  if (stage === 'preview' && preview)
    return (
      <>
        {heading(isPublic ? t('handoff.review.both') : t('handoff.review'))}
        <SheetScroll>
          <Dialog.Description>{t('handoff.english')}</Dialog.Description>
          <div className={isPublic ? 'report-both' : undefined}>
          <section className="report-parts">
            {isPublic && <h4>{t('handoff.private.title')}</h4>}
            <ReportPreview title={preview.title} body={preview.body} />
            {preview.facts.excerpt && <div className={x.logBox}><h4>{t('handoff.log.title')}</h4><pre className={x.logText}>{preview.facts.excerpt.text}</pre></div>}
            {preview.found && <div className={x.logBox}><h4>{t('report.found')}</h4><pre className={x.logText}>{preview.found}</pre></div>}
            {preview.own && <p className="said"><b>{t('handoff.note')}</b>{preview.own}</p>}
            {preview.facts.contact && <p className="said"><b>{t('handoff.contact')}</b>{preview.facts.contact}</p>}
          </section>
          {isPublic && (
            <section className="report-parts">
              <h4>{t('handoff.public.title')}</h4>
              <IssuePreview title={isPublic.title} body={isPublic.body} />
              <p className="small">{isPublic.automatic ? t('handoff.public.auto') : t('handoff.public.hand')}</p>
            </section>
          )}
          </div>
          <p className="small">{offers.month ? t('handoff.privacyMonth') : t('handoff.privacy')}</p>
          <div className="report-more">
            <CopyReport title={preview.title} body={[preview.body, preview.facts.note].filter(Boolean).join('\n\n')} />
            {publicInstead}
          </div>
        </SheetScroll>
        {/* beside the button that was pressed, never out of sight */}
        {earlier && <p role="alert" className="status err">{t('handoff.earlier')}</p>}
        {status !== undefined && <p role="alert" className="status err">{status === 429 ? t('handoff.later') : t('handoff.error')}</p>}
        <div className="report-foot">
          {/* what is promised above is what is asked for, so it waits for the answer to that */}
          <button type="button" className="btn ember" disabled={busy || !offers.asked || (!!offers.issues && !next)} onClick={() => { void send(); }}>{busy ? t('handoff.sending') : earlier ? t('handoff.earlier.send') : isPublic ? t('handoff.send.both') : t('handoff.send')}</button>
          {earlier && <button type="button" className="link" onClick={() => { setDelivery(earlier); }}>{t('handoff.earlier.open')}</button>}
          {edit}
        </div>
      </>
    );

  return (
    <>
      {heading(subject.asks ? t('report.title') : t('problem.title'))}
      <form ref={form} className="sheet-form" noValidate onSubmit={(e) => { e.preventDefault(); review(); }}>
        <SheetScroll>
          <Dialog.Description>{!enabled ? t('report.public.lede') : subject.asks ? t('report.lede') : t('problem.description')}</Dialog.Description>
          <div className="report-form">
            {subject.summary && <p className="small">{t(`problem.diagnostic.${subject.summary}`)}</p>}
            {found && (
              <div className={x.logBox}>
                <h4 id="report-found">{t('report.found')}</h4>
                <p className="small">{t('report.found.why')}</p>
                {/* in reach of the arrow keys, as it scrolls */}
                <pre className={`${x.logText} ${x.foundText}`} role="region" aria-labelledby="report-found" tabIndex={0}>{found}</pre>
              </div>
            )}
            {subject.asks && <Worked value={works} missing={tried && works === undefined} change={setWorks} />}
            <Field label={problem ? t('problem.what') : t('report.note')} error={noteError}>{(id) => (
              <textarea id={id} className="input" data-first={!subject.asks || undefined} rows={4} value={note} maxLength={room} aria-invalid={!!noteError || undefined} placeholder={t('problem.placeholder')} onChange={(e) => {
                setNote(e.target.value);
                setRefused((r) => ({ ...r, note: undefined }));
              }} />
            )}</Field>
            {/* read out now and then, not at every key */}
            {found && left <= 200 && <><p className="small">{t('report.left', { count: left })}</p><p className="visually-hidden" role="status">{t('report.left', { count: [0, 20, 50, 100].find((n) => left <= n) ?? 200 })}</p></>}
            <p className="small">{t('handoff.noSecrets')}</p>
            {subject.asks && <DeviceFields device={device} change={setDevice} busy={busy} />}
            {enabled && <ContactField mail={offers.mail} value={contact} error={contactError} onChange={(e) => {
              setContact(e.target.value);
              setRefused((r) => ({ ...r, contact: undefined }));
            }} />}
            {enabled && !!subject.log?.length && <LogReview log={subject.log} lines={lines} setLines={setLines} busy={busy} included={!!excerpt} change={setExcerpt} />}
            {enabled && <div className="report-more">{publicInstead}</div>}
          </div>
        </SheetScroll>
        {stuck && <p role="alert" className="status err">{t('handoff.cannotBuild')}</p>}
        <div className="report-foot">
          <button type="submit" className="btn ember">{t('report.preview')}</button>
          <Dialog.Close className="link" onClick={() => { drafts.delete(draftOf(subject)); }}>{t('ask.notNow')}</Dialog.Close>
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
