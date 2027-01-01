'use client';
// "Report a problem", from any step: what happened, in the person's words, with where Kiln was and the browser filled
// in and an optional way to reach the person. As the device report (ReportDialog.tsx): the sheet shows the
// issue exactly as GitHub will have it and says it's public, Send opens it through /api/report, and GitHub's own form,
// filled in the same, is one click away and the way on when Kiln can't send. Nothing is sent or kept unless the person
// presses Send.
import { useKilnT } from '../i18n/kiln';
import * as Dialog from '@radix-ui/react-dialog';
import { useEffect, useState } from 'react';
import { ENGLISH } from '../i18n/made';
import { useText } from '../i18n/I18n';
import { ContactField, Field, routeTransport, SendError, SentSheet, toContact, type ReportTransport, type Sent } from './ReportDialog';
import { cleanContact, CONTACT_EMAIL, MAIL } from './report';
import { PROBLEM_LIMITS, cleanProblem, problemGithubForm, problemIssueOf, problemPrefilled, problemProblems, type ProblemFields, type ProblemPrefill, type ProblemProblems } from './problem';
import { problemDemo } from './demo';
import type { Diagnostic } from './diagnostics';
import { CopyReport, ReportPreview } from './CopyReport';
import { usePrivateInstead, type Draft } from './privateInstead';
import { BackButton } from '../components/Nav';
import d from '../components/DialogSheet.module.css';
import './report.css';

type Stage = 'form' | 'preview' | 'sending' | 'sent' | 'error';

/** The issue as GitHub will show it: its title, then its markdown, exactly as sent. */
export const problemPreviewOf = (f: ProblemFields) => problemIssueOf(cleanProblem(f));

type Snapshot = ProblemPrefill & { available?: Diagnostic };

export function ProblemSheet({ prefill, transport = routeTransport, start = 'form', fill, onPrivate }: {
  prefill: Snapshot; transport?: ReportTransport; start?: Stage; fill?: Partial<ProblemFields>;
  /** Opens this screen's private report with the draft; `f`: everything written here, to keep. */
  onPrivate?: (draft: Draft, f: ProblemFields) => void;
}) {
  const t = useKilnT();
  const tx = useText();
  const [f, setF] = useState<ProblemFields>(() => ({ ...problemPrefilled(prefill), ...fill }));
  const [stage, setStage] = useState<Stage>(start);
  const [shown, setShown] = useState<ProblemProblems>({});
  const [access, setAccess] = useState<{ token: string } | 'off' | undefined>();
  const [honeypot, setHoneypot] = useState('');
  const [sent, setSent] = useState<Sent>();
  const [why, setWhy] = useState('');
  useEffect(() => { let live = true; void transport.open().then((a) => { if (live) setAccess(a); }); return () => { live = false; }; }, [transport]);
  useEffect(() => { if (start === 'sent' || start === 'error') void go(start); }, []); // eslint-disable-line react-hooks/exhaustive-deps
  const set = (k: Exclude<keyof ProblemFields, 'diagnostic'>) => (e: { target: { value: string } }) => { setF((x) => ({ ...x, [k]: e.target.value })); };
  const setContact = (e: { target: { value: string } }) => { set('contact')(e); setShown((x) => ({ ...x, contact: undefined })); };
  const toPrivate = onPrivate && (() => { onPrivate({ contact: f.contact, note: [f.what, f.steps].map((x) => x.trim()).filter(Boolean).join('\n\n') }, f); });
  function problem(k: keyof typeof PROBLEM_LIMITS) {
    const value = shown[k];
    if (!value) return undefined;
    if (value === `Keep this under ${PROBLEM_LIMITS[k]} characters.`) return t('report.problem.tooLong', { n: PROBLEM_LIMITS[k] });
    if (value === CONTACT_EMAIL) return `${t('report.contact.email', { email: MAIL })} ${t('report.contact.nameOnly')}`;
    if (value === 'Use only letters, numbers, and simple punctuation.') return t('report.problem.characters');
    return value === ENGLISH.kiln?.['problem.missing'] ? t('problem.missing') : value;
  }
  const off = access === 'off';
  const form = problemGithubForm(f);
  const github = form.url;
  const cut = form.cut && <p className="small" role="note">{t('report.cutCopy')}</p>;

  function preview() {
    const wrong = problemProblems(cleanProblem(f));
    setShown(wrong);
    if (!Object.keys(wrong).length) setStage('preview');
    else if (Object.keys(wrong).join() === 'contact') toContact();
  }

  async function go(demo?: 'sent' | 'error') {
    const a = access ?? await transport.open();
    if (a === 'off') { setAccess('off'); setStage('preview'); return; }
    setStage('sending');
    try {
      const r = demo === 'error' ? Promise.reject(new SendError(t('report.why.github'))) : transport.send(cleanProblem(f), a.token, honeypot, 'problem');
      setSent(await r);
      setStage('sent');
    } catch (e) {
      const err = e instanceof SendError ? e : new SendError(t('report.error.title'));
      if (err.problems) { setShown(err.problems as ProblemProblems); setStage('form'); return; }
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
        <Dialog.Description>{tx(why)} {t('report.error.github')}</Dialog.Description>
        {cut}
        <div className="report-foot">
          <a className="btn ember" href={github} target="_blank" rel="noreferrer">{t('report.githubInstead')}</a>
          <CopyReport {...problemPreviewOf(f)} />
          <BackButton go={{ run: () => { setStage('preview'); } }} label={t('common.back')} />
        </div>
      </>
    );
  }
  if (stage === 'preview' || stage === 'sending') {
    const { title, body } = problemPreviewOf(f);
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
          <button type="button" className="link" disabled={stage === 'sending'} onClick={() => { setStage('form'); }}>{t('report.edit')}</button>
          {stage === 'preview' && <CopyReport title={title} body={body} />}
          {!off && <a className="link" href={github} target="_blank" rel="noreferrer">{t('report.githubInstead')}</a>}
        </div>
      </>
    );
  }
  return (
    <>
      <Dialog.Title asChild><h3>{t('problem.title')}</h3></Dialog.Title>
      <Dialog.Description>{t('problem.description')}</Dialog.Description>
      <form className="report-form" onSubmit={(e) => { e.preventDefault(); preview(); }} noValidate>
        <Field label={t('problem.what')} error={problem('what')}>{(id) => <textarea id={id} className="input" data-first rows={4} value={f.what} onChange={set('what')} maxLength={4000} placeholder={t('problem.placeholder')} />}</Field>
        <Field label={t('problem.steps')} error={problem('steps')}>{(id) => <textarea id={id} className="input" rows={3} value={f.steps} onChange={set('steps')} maxLength={4000} />}</Field>
        <fieldset>
          <legend>{t('report.read')}</legend>
          <div className="fields">
            <Field label={t('problem.where')} error={problem('where')}>{(id) => <input id={id} className="input" value={f.where} onChange={set('where')} maxLength={120} autoComplete="off" />}</Field>
            <Field label={t('problem.browser')} error={problem('browser')}>{(id) => <input id={id} className="input" value={f.browser} onChange={set('browser')} maxLength={80} autoComplete="off" />}</Field>
          </div>
        </fieldset>
        {prefill.available && (
          <label className="report-diagnostic">
            <input type="checkbox" checked={!!f.diagnostic} onChange={(e) => {
              const diagnostic = e.target.checked ? prefill.available : undefined;
              setF((current) => ({ ...current, diagnostic }));
            }} />
            <span>{t('problem.include')}<span className="small">{t(`problem.diagnostic.${prefill.available}`)}</span></span>
          </label>
        )}
        <ContactField value={f.contact} onChange={setContact} error={problem('contact')} onPrivate={toPrivate} />
        {/* for bots only: hidden from people and screen readers, and never autofilled */}
        <div className="report-trap" aria-hidden="true">
          <label>{t('report.trap')}<input name="kiln_leave_empty" tabIndex={-1} autoComplete="off" value={honeypot} onChange={(e) => { setHoneypot(e.target.value); }} /></label>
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

const Flag = () => (
  <svg className="flag-glyph" viewBox="0 0 24 24" width="15" height="15" fill="none" stroke="currentColor" strokeWidth={1.6} strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
    <path d="M5 21V4M5 4h11l-2 4 2 4H5" />
  </svg>
);

/**
 * "Report a problem" as a quiet link, and the sheet it opens. `where`: what the page says of where Kiln is, read when
 * the sheet opens (whereLine). In a demo build, `&problem=form|preview|sent|error|off` opens it at that stage; `demos`
 * false: this one doesn't (the Shell's second place for it, so a demo opens one sheet).
 */
export function ReportProblem({ where, browser, transport, demos = true, diagnostic, what, label }: {
  where: () => string;
  browser: () => string;
  transport?: ReportTransport;
  demos?: boolean;
  diagnostic?: Diagnostic;
  what?: string;
  label?: string;
}) {
  const t = useKilnT();
  const [demo] = useState(() => (demos ? problemDemo() : undefined));
  // read as it opens, not at each render: where Kiln is then, and the browser (known only in the browser)
  const read = (): Snapshot => ({ where: where(), browser: browser(), what, available: diagnostic });
  const [prefill, setPrefill] = useState<Snapshot>(() => (demo ? read() : {}));
  const [open, setOpen] = useState(!!demo);
  // what was written here while the private report is open instead; an ordinary close forgets it
  const [kept, setKept] = useState<ProblemFields>();
  const { go, onCloseAutoFocus } = usePrivateInstead(() => { setOpen(false); });
  return (
    <Dialog.Root open={open} onOpenChange={(o) => { if (o) setPrefill(read()); else setKept(undefined); setOpen(o); }}>
      <Dialog.Trigger className="link report-problem">{label ?? <><Flag />{t('problem.title')}</>}</Dialog.Trigger>
      <Dialog.Portal>
        <Dialog.Overlay className="overlay" />
        <Dialog.Content className={`sheet report ${d.sheet}`} onOpenAutoFocus={(e) => {
          const first = (e.currentTarget as HTMLElement | null)?.querySelector<HTMLElement>('[data-first]');
          if (first) { e.preventDefault(); first.focus(); }
        }} onCloseAutoFocus={onCloseAutoFocus}>
          {open && <ProblemSheet prefill={prefill} transport={transport ?? demo?.transport ?? routeTransport} start={demo?.stage} fill={kept ?? demo?.fill} onPrivate={go && ((draft, f) => { setKept(f); go(draft); })} />}
        </Dialog.Content>
      </Dialog.Portal>
    </Dialog.Root>
  );
}
