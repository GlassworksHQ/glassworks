'use client';
// "Tell us how it went": a device report from Kiln, without a GitHub account. What Kiln read comes filled in and can
// be changed; the person adds what worked and what didn't. Before anything is sent the sheet shows the issue exactly as
// GitHub will have it (issueOf, the route's own builder), and says it's public. Send opens it through /api/report and
// links it; GitHub's own form, filled in the same, is always one click away, and the way on when Kiln can't send.
// Nothing is sent or kept unless the person presses Send.
import * as Dialog from '@radix-ui/react-dialog';
import { useEffect, useId, useState, type ReactNode } from 'react';
import { CHARACTERS, clean, cleanContact, CONTACT_EMAIL, CONTACT_MAX, FLOWS, githubForm, GRADES, hasEmail, issueOf, LIMITS, MAIL, OS_KINDS, prefilled, problems, STEPS, type Problems, type ReportFields, type ReportPrefill } from './report';
import type { ProblemFields, ReportKind } from './problem';
import { reportDemo } from './demo';
import { CopyReport, ReportPreview } from './CopyReport';
import { usePrivateInstead, type Draft } from './privateInstead';
import { BackButton } from '../components/Nav';
import d from '../components/DialogSheet.module.css';
import { useText } from '../i18n/I18n';
import { kilnText as t, useKilnT } from '../i18n/kiln';
import { mailAddress } from '../../../../../gather/worker/public/kiln-report.mjs';
import { ENGLISH } from '../i18n/made';
import { rich } from '../i18n/rich';
import './report.css';

export interface Sent { url: string; number: number }

/** Why Send didn't work, in Kiln's words; `problems`: the route found these in the fields. */
export class SendError extends Error {
  constructor(message: string, readonly problems?: Problems) { super(message); }
}

/** How the sheet reaches the route. The page's is real; demos and tests bring their own. */
export interface ReportTransport {
  /** Whether Kiln can send from here, and the time token for this form. */
  open(): Promise<{ token: string } | 'off'>;
  /** `kind`: a problem report's fields; without it, a device report's. */
  send(fields: ReportFields | ProblemFields, token: string, honeypot: string, kind?: ReportKind): Promise<Sent>;
}

const why = (error: string): string | undefined => ({
  'rate-limited': () => t('report.why.rateLimited'),
  'too-fast': () => t('report.why.tooFast'),
  expired: () => t('report.why.expired'),
  github: () => t('report.why.github'),
  'not-configured': () => t('report.why.notConfigured'),
} as Record<string, () => string>)[error]?.();

/**
 * A problem report.ts found (here, or in the route, whose answer is English JSON), in the person's language. Its English
 * is the problem's identity: report.ts says each one in one of these ways (test/i18n-report.test.ts holds them to it).
 * Any other words (a route that says it its own way) are shown as they came.
 */
export function problemText(t: ReturnType<typeof useKilnT>, field: keyof ReportFields, english: string): string {
  if (english === `Keep this under ${LIMITS[field]} characters.`) return t('report.problem.tooLong', { n: LIMITS[field] });
  if (english === CONTACT_EMAIL) return `${t('report.contact.email', { email: MAIL })} ${t('report.contact.nameOnly')}`;
  if (english === 'Use a version number like 0.2.0.') return t('report.problem.version');
  if (english === CHARACTERS) return t('report.problem.characters');
  return english === ENGLISH.kiln?.[`report.problem.${field}`] ? t(`report.problem.${field}`) : english;
}

/** How long a request to the route may take, its answer read included, before the sheet gives up on it. */
export const REQUEST_MS = 20_000;

/** `init` with a deadline, and what's read of the answer within it; past it, the request is aborted and this throws. */
async function timed<T>(url: string, init: RequestInit, read: (r: Response) => Promise<T>, ms: number): Promise<T> {
  const abort = new AbortController();
  const timer = setTimeout(() => abort.abort(), ms);
  try { return await read(await fetch(url, { ...init, signal: abort.signal })); } finally { clearTimeout(timer); }
}

/** The page's: Kiln's own route, each request bounded by `ms`. */
export function routeTransportFor(ms = REQUEST_MS): ReportTransport {
  return {
    async open() {
      try {
        // Main Kiln's /api/report holds credentials; same-origin beta previews call it directly.
        const j = await timed('/api/report', { cache: 'no-store' }, async (res) => (res.ok ? ((await res.json()) as { token?: unknown }) : {}), ms);
        return typeof j.token === 'string' ? { token: j.token } : 'off';
      } catch { return 'off'; }
    },
    async send(fields, token, honeypot, kind) {
      let got: { status: number; ok: boolean; j: { url?: unknown; number?: unknown; error?: unknown; problems?: Problems } };
      try {
        got = await timed('/api/report', { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify({ ...(kind && kind !== 'device' ? { kind } : {}), fields, token, kiln_leave_empty: honeypot }) },
          async (res) => ({ status: res.status, ok: res.ok, j: await res.json().catch(() => ({})) }), ms);
      } catch { throw new SendError(t('report.send.unreachable')); }
      const { j, status, ok } = got;
      if (ok && typeof j.url === 'string' && typeof j.number === 'number') return { url: j.url, number: j.number };
      if (status === 422 && j.problems) throw new SendError(t('report.send.problems'), j.problems);
      throw new SendError(why(typeof j.error === 'string' ? j.error : '') ?? t('report.send.failed'));
    },
  };
}

export const routeTransport = routeTransportFor();

type Stage = 'form' | 'preview' | 'sending' | 'sent' | 'error';

/** The issue as GitHub will show it: its title, then its markdown, exactly as sent. */
export const previewOf = (f: ReportFields) => issueOf(clean(f));

/** To an open form's contact field, which can be out of sight: Preview waits for it. */
export const toContact = () => { document.querySelector<HTMLElement>('.report-form [aria-invalid="true"]')?.focus(); };

export function Field({ label, error, children }: { label: string; error?: string; children: (id: string) => ReactNode }) {
  const id = useId();
  return (
    <label className="field" htmlFor={id}>
      <span>{label}</span>
      {children(id)}
      {error && <span className="status err" role="alert">{error}</span>}
    </label>
  );
}

export function ReportSheet({ prefill, transport = routeTransport, start = 'form', fill, onPrivate }: {
  prefill: ReportPrefill; transport?: ReportTransport; start?: Stage; fill?: Partial<ReportFields>;
  /** Opens this screen's private report with the draft; `f`: everything written here, to keep. */
  onPrivate?: (draft: Draft, f: ReportFields) => void;
}) {
  const t = useKilnT();
  const tx = useText();
  const [f, setF] = useState<ReportFields>(() => ({ ...prefilled(prefill), ...fill }));
  const [stage, setStage] = useState<Stage>(start);
  const [shown, setShown] = useState<Problems>({});
  const [access, setAccess] = useState<{ token: string } | 'off' | undefined>();
  const [honeypot, setHoneypot] = useState('');
  const [sent, setSent] = useState<Sent>();
  const [whyNot, setWhy] = useState('');
  const problem = (k: keyof ReportFields) => (shown[k] ? problemText(t, k, shown[k]) : undefined);
  useEffect(() => { let live = true; void transport.open().then((a) => { if (live) setAccess(a); }); return () => { live = false; }; }, [transport]);
  useEffect(() => { if (start === 'sent' || start === 'error') void go(start); }, []); // eslint-disable-line react-hooks/exhaustive-deps
  const set = (k: keyof ReportFields) => (e: { target: { value: string } }) => setF((x) => ({ ...x, [k]: e.target.value }));
  const setContact = (e: { target: { value: string } }) => { set('contact')(e); setShown((x) => ({ ...x, contact: undefined })); };
  const toPrivate = onPrivate && (() => {
    const note = ([['worked', f.worked], ['didnt', f.didnt]] as const).filter(([, v]) => v.trim()).map(([k, v]) => `${t(`report.field.${k}`)}: ${v.trim()}`).join('\n\n');
    onPrivate({ contact: f.contact, note }, f);
  });
  const off = access === 'off';
  const form = githubForm(f);
  const github = form.url;
  /** Said wherever GitHub's form is offered, when it gets less than was written. */
  const cut = form.cut && <p className="small" role="note">{t('report.cutCopy')}</p>;

  function preview() {
    const wrong = problems(clean(f));
    setShown(wrong);
    if (!Object.keys(wrong).length) setStage('preview');
    else if (Object.keys(wrong).join() === 'contact') toContact();
  }

  async function go(demo?: 'sent' | 'error') {
    const a = access ?? await transport.open();
    if (a === 'off') { setAccess('off'); setStage('preview'); return; }
    setStage('sending');
    try {
      const r = demo === 'error' ? Promise.reject(new SendError(why('github')!)) : transport.send(clean(f), a.token, honeypot);
      setSent(await r);
      setStage('sent');
    } catch (e) {
      const err = e instanceof SendError ? e : new SendError(t('report.error.title'));
      if (err.problems) { setShown(err.problems); setStage('form'); return; }
      // its English, as the transport made it (i18n/made.ts)
      if (/a long time/.test(err.message)) void transport.open().then(setAccess);
      setWhy(err.message);
      setStage('error');
    }
  }

  if (stage === 'sent' && sent) {
    return <SentSheet sent={sent} contact={cleanContact(f.contact)} />;
  }
  if (stage === 'error') {
    return (
      <>
        <Dialog.Title asChild><h3>{t('report.error.title')}</h3></Dialog.Title>
        <Dialog.Description>{tx(whyNot)} {t('report.error.github')}</Dialog.Description>
        {cut}
        <div className="report-foot">
          <a className="btn ember" href={github} target="_blank" rel="noreferrer">{t('report.githubInstead')}</a>
          <CopyReport {...previewOf(f)} />
          <BackButton go={{ run: () => { setStage('preview'); } }} label={t('common.back')} />
        </div>
      </>
    );
  }
  if (stage === 'preview' || stage === 'sending') {
    const { title, body } = previewOf(f);
    return (
      <>
        <Dialog.Title asChild><h3>{t('report.preview.title')}</h3></Dialog.Title>
        <Dialog.Description>{t('report.preview.body')}</Dialog.Description>
        <ReportPreview title={title} body={body} />
        {off && <p className="small" role="status">{t('report.preview.off')}</p>}
        {cut}
        <div className="report-foot">
          {off
            ? <a className="btn ember" href={github} target="_blank" rel="noreferrer">{t('report.github')}</a>
            : <button type="button" className="btn ember" disabled={stage === 'sending' || !access} onClick={() => void go()}>{stage === 'sending' ? t('report.sending') : t('report.send')}</button>}
          <button type="button" className="link" disabled={stage === 'sending'} onClick={() => setStage('form')}>{t('report.edit')}</button>
          {stage === 'preview' && <CopyReport title={title} body={body} />}
          {!off && <a className="link" href={github} target="_blank" rel="noreferrer">{t('report.githubInstead')}</a>}
        </div>
      </>
    );
  }
  return (
    <>
      <Dialog.Title asChild><h3>{t('report.title')}</h3></Dialog.Title>
      <Dialog.Description>{t('report.lede')}</Dialog.Description>
      <form className="report-form" onSubmit={(e) => { e.preventDefault(); preview(); }} noValidate>
        <fieldset>
          <legend>{t('report.read')}</legend>
          <div className="fields">
            <Field label={t('report.field.model')} error={problem('model')}>{(id) => <input id={id} className="input" value={f.model} onChange={set('model')} maxLength={100} autoComplete="off" />}</Field>
            <Field label={t('report.field.android')} error={problem('android')}>{(id) => <input id={id} className="input" value={f.android} onChange={set('android')} maxLength={40} autoComplete="off" />}</Field>
            <Field label={t('report.field.abi')} error={problem('abi')}>{(id) => <input id={id} className="input" value={f.abi} onChange={set('abi')} maxLength={80} autoComplete="off" />}</Field>
            <Field label={t('report.field.appVersion')} error={problem('appVersion')}>{(id) => <input id={id} className="input" value={f.appVersion} onChange={set('appVersion')} maxLength={40} placeholder="0.2.0" autoComplete="off" />}</Field>
            <Field label={t('report.field.flow')} error={problem('flow')}>{(id) => (
              <select id={id} className="select" value={f.flow} onChange={set('flow')}>
                <option value="">{t('report.choose')}</option>
                {/* the options as the person reads them; the issue keeps the template's English (report.ts FLOWS) */}
                {Object.keys(FLOWS).map((k) => <option key={k} value={k}>{t(`report.flow.${k}`)}</option>)}
              </select>
            )}</Field>
            <Field label={t('report.field.step')} error={problem('step')}>{(id) => (
              <select id={id} className="select" value={f.step} onChange={set('step')}>
                <option value="">{t('report.skip')}</option>
                {Object.keys(STEPS).map((k) => <option key={k} value={k}>{t(`report.step.${k}`)}</option>)}
              </select>
            )}</Field>
          </div>
        </fieldset>
        <div className="fields">
          <Field label={t('report.field.osKind')} error={problem('osKind')}>{(id) => (
            <select id={id} className="select" value={f.osKind} onChange={set('osKind')}>
              <option value="">{t('report.pick')}</option>
              {Object.keys(OS_KINDS).map((k) => <option key={k} value={k}>{t(`report.os.${k}`)}</option>)}
            </select>
          )}</Field>
          {f.osKind === 'custom'
            ? <Field label={t('report.field.customOs')} error={problem('customOs')}>{(id) => <input id={id} className="input" value={f.customOs} onChange={set('customOs')} maxLength={100} placeholder={t('report.placeholder.customOs')} autoComplete="off" />}</Field>
            : <span />}
        </div>
        <Field label={t('report.field.worked')} error={problem('worked')}>{(id) => <textarea id={id} className="input" data-first rows={3} value={f.worked} onChange={set('worked')} maxLength={4000} placeholder={t('report.placeholder.worked')} />}</Field>
        <Field label={t('report.field.didnt')} error={problem('didnt')}>{(id) => <textarea id={id} className="input" rows={3} value={f.didnt} onChange={set('didnt')} maxLength={4000} placeholder={t('report.placeholder.didnt')} />}</Field>
        <Field label={t('report.field.clarity')} error={problem('clarity')}>{(id) => (
          <select id={id} className="select" value={f.clarity} onChange={set('clarity')}>
            <option value="">{t('report.noClarity')}</option>
            {GRADES.map((g) => <option key={g} value={g}>{g}</option>)}
          </select>
        )}</Field>
        <ContactField value={f.contact} onChange={setContact} error={problem('contact')} onPrivate={toPrivate} />
        {/* for bots only: hidden from people and screen readers, and never autofilled */}
        <div className="report-trap" aria-hidden="true">
          <label>{t('report.trap')}<input name="kiln_leave_empty" tabIndex={-1} autoComplete="off" value={honeypot} onChange={(e) => setHoneypot(e.target.value)} /></label>
        </div>
        {cut}
        <div className="report-foot">
          <button type="submit" className="btn ember">{t('report.preview')}</button>
          <a className="link" href={github} target="_blank" rel="noreferrer">{t('report.githubInstead')}</a>
          <Dialog.Close className="link">{t('ask.notNow')}</Dialog.Close>
        </div>
      </form>
    </>
  );
}

/** "Thanks, it's on GitHub", on both reports. Without a contact, how to follow the issue: we can't reach them. */
export function SentSheet({ sent, contact }: { sent: Sent; contact: string }) {
  const t = useKilnT();
  const at = sent.url.replace(/^https:\/\//, '');
  const number = String(sent.number);
  const email = (subject?: string) => <a className="link" href={`mailto:${MAIL}${subject ? `?subject=${encodeURIComponent(subject)}` : ''}`}>{MAIL}</a>;
  return (
    <>
      <Dialog.Title asChild><h3>{t('report.sent.title')}</h3></Dialog.Title>
      {contact
        ? <Dialog.Description>{t('report.sent.body', { number })}</Dialog.Description>
        : (
          <>
            <Dialog.Description>{rich(t, 'report.sent.noContact', { link: <a className="link" href={sent.url} target="_blank" rel="noreferrer">{at}</a> }, { number })}</Dialog.Description>
            <ul className="report-next">
              <li>{t('report.next.updates')}</li>
              <li>{t('report.next.done')}</li>
              {/* the subject is for us, so it stays English */}
              <li>{rich(t, 'report.next.email', { email: email(`Issue #${number}`) })}</li>
            </ul>
          </>
        )}
      <div className="report-foot">
        <a className="btn ember" href={sent.url} target="_blank" rel="noreferrer">{t('report.sent.see')}</a>
        <Dialog.Close className="link">{t('common.close')}</Dialog.Close>
      </div>
    </>
  );
}

/**
 * How to reach the person. A private report takes an email address, for the reply. A public one takes a name only: an
 * address in it stays as typed, the line under it (where a reply by email is possible) stands out, and the report can't
 * be previewed or sent until it's gone (report.ts problems).
 */
export function ContactField({ value, onChange, error, audience = 'public', mail = false, answers = false, disabled, onPrivate }: {
  value: string;
  onChange: (e: { target: { value: string } }) => void;
  error?: string;
  audience?: 'public' | 'private';
  /** Gather sends emails about a reply. Without that, no word about them. */
  mail?: boolean;
  /** And they can be answered by email. */
  answers?: boolean;
  disabled?: boolean;
  /** Public: opens this screen's private report, where there is one. */
  onPrivate?: () => void;
}) {
  const id = useId();
  const t = useKilnT();
  const open = audience === 'public';
  const email = open && hasEmail(value);
  return (
    <div className="field">
      {/* in a span, as Field's label words are (.field > span); the line under it stays outside the label */}
      <span><label htmlFor={id}>{open ? t('report.contact.name') : t('report.contact.label')}</label></span>
      <input id={id} className="input" value={value} onChange={onChange} disabled={disabled} maxLength={CONTACT_MAX} placeholder={open ? undefined : t('handoff.contactHint')} autoComplete="off" autoCapitalize="none" spellCheck={false} aria-describedby={`${id}-why`} aria-invalid={email || undefined} />
      {open ? (
        <span id={`${id}-why`} className={email ? 'small contact-note' : 'small'} role="status">
          {onPrivate
            ? rich(t, 'report.contact.private', { link: <button type="button" className="link" onClick={onPrivate}>{t('report.contact.private.link')}</button> })
            : rich(t, 'report.contact.email', { email: <a className="link" href={`mailto:${MAIL}`}>{MAIL}</a> })}
          {email && ` ${t('report.contact.nameOnly')}`}
        </span>
      ) : <span id={`${id}-why`} className="small">
        {!mail ? t('handoff.contactSeen') : mailAddress(value) ? t('handoff.contactMail') + (answers ? ' ' + t('handoff.contactAnswer') : '') : t('handoff.contactWhy')}
      </span>}
      {error && !email && <span className="status err" role="alert">{error}</span>}
    </div>
  );
}

/**
 * "Tell us how it went" as a link-styled button, and the sheet it opens. `prefill`: what Kiln read. In a demo build,
 * `&report=form|preview|sent|error|off` opens it at that stage (./demo.ts).
 */
export function ReportButton({ prefill, children, transport }: { prefill: ReportPrefill; children?: ReactNode; transport?: ReportTransport }) {
  const t = useKilnT();
  const [demo] = useState(() => reportDemo());
  const [open, setOpen] = useState(!!demo);
  // what was written here while the private report is open instead; an ordinary close forgets it
  const [kept, setKept] = useState<ReportFields>();
  const { go, onCloseAutoFocus } = usePrivateInstead(() => { setOpen(false); });
  return (
    <Dialog.Root open={open} onOpenChange={(o) => { if (!o) setKept(undefined); setOpen(o); }}>
      <Dialog.Trigger className="link">{children ?? t('report.button')}</Dialog.Trigger>
      <Dialog.Portal>
        <Dialog.Overlay className="overlay" />
        {/* the person's part first: what Kiln read is already there */}
        <Dialog.Content className={`sheet report ${d.sheet}`} onOpenAutoFocus={(e) => {
          const first = (e.currentTarget as HTMLElement | null)?.querySelector<HTMLElement>('[data-first]');
          if (first) { e.preventDefault(); first.focus(); }
        }} onCloseAutoFocus={onCloseAutoFocus}>
          {open && <ReportSheet prefill={prefill} transport={transport ?? demo?.transport ?? routeTransport} start={demo?.stage} fill={kept ?? demo?.fill} onPrivate={go && ((draft, f) => { setKept(f); go(draft); })} />}
        </Dialog.Content>
      </Dialog.Portal>
    </Dialog.Root>
  );
}
