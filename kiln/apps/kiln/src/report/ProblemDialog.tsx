'use client';
// "Report a problem", from any step: what happened, in the person's words, with where Kiln was and the browser filled
// in and an optional GitHub username to follow up with. As the device report (ReportDialog.tsx): the sheet shows the
// issue exactly as GitHub will have it and says it's public, Send opens it through /api/report, and GitHub's own form,
// filled in the same, is one click away and the way on when Kiln can't send. Nothing is sent or kept unless the person
// presses Send.
import * as Dialog from '@radix-ui/react-dialog';
import { useEffect, useState } from 'react';
import { Field, GITHUB_DOWN, GithubField, routeTransport, SendError, type ReportTransport, type Sent } from './ReportDialog';
import { cleanProblem, problemGithubForm, problemIssueOf, problemPrefilled, problemProblems, type ProblemFields, type ProblemPrefill, type ProblemProblems } from './problem';
import { problemDemo } from './demo';
import { DIAGNOSTICS, type Diagnostic } from './diagnostics';
import { CopyReport, ReportPreview } from './CopyReport';
import './report.css';

type Stage = 'form' | 'preview' | 'sending' | 'sent' | 'error';

/** The issue as GitHub will show it: its title, then its markdown, exactly as sent. */
export const problemPreviewOf = (f: ProblemFields) => problemIssueOf(cleanProblem(f));

type Snapshot = ProblemPrefill & { available?: Diagnostic };

export function ProblemSheet({ prefill, transport = routeTransport, start = 'form', fill }: { prefill: Snapshot; transport?: ReportTransport; start?: Stage; fill?: Partial<ProblemFields> }) {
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
  const off = access === 'off';
  const form = problemGithubForm(f);
  const github = form.url;
  const cut = form.cut && <p className="small" role="note">GitHub&apos;s form can&apos;t fit all your answers. You can copy the full report from the preview.</p>;

  function preview() {
    const wrong = problemProblems(cleanProblem(f));
    setShown(wrong);
    if (!Object.keys(wrong).length) setStage('preview');
  }

  async function go(demo?: 'sent' | 'error') {
    const a = access ?? await transport.open();
    if (a === 'off') { setAccess('off'); setStage('preview'); return; }
    setStage('sending');
    try {
      const r = demo === 'error' ? Promise.reject(new SendError(GITHUB_DOWN)) : transport.send(cleanProblem(f), a.token, honeypot, 'problem');
      setSent(await r);
      setStage('sent');
    } catch (e) {
      const err = e instanceof SendError ? e : new SendError('Kiln couldn\'t send it.');
      if (err.problems) { setShown(err.problems as ProblemProblems); setStage('form'); return; }
      if (/a long time/.test(err.message)) void transport.open().then(setAccess);
      setWhy(err.message);
      setStage('error');
    }
  }

  if (stage === 'sent' && sent) {
    return (
      <>
        <Dialog.Title asChild><h3>Thanks, it&apos;s on GitHub</h3></Dialog.Title>
        <Dialog.Description>Your report is issue #{sent.number}. Anyone can read it there, and we may ask a question under it.</Dialog.Description>
        <div className="report-foot">
          <a className="btn ember" href={sent.url} target="_blank" rel="noreferrer">See it on GitHub</a>
          <Dialog.Close className="link">Close</Dialog.Close>
        </div>
      </>
    );
  }
  if (stage === 'error') {
    return (
      <>
        <Dialog.Title asChild><h3>Kiln couldn&apos;t send it</h3></Dialog.Title>
        <Dialog.Description>{why} GitHub&apos;s form opens with your report filled in. It needs a GitHub account.</Dialog.Description>
        {cut}
        <div className="report-foot">
          <a className="btn ember" href={github} target="_blank" rel="noreferrer">Open it on GitHub instead</a>
          <CopyReport {...problemPreviewOf(f)} />
          <button type="button" className="link" onClick={() => { setStage('preview'); }}>Back</button>
        </div>
      </>
    );
  }
  if (stage === 'preview' || stage === 'sending') {
    const { title, body } = problemPreviewOf(f);
    return (
      <>
        <Dialog.Title asChild><h3>This goes on GitHub, in public</h3></Dialog.Title>
        <Dialog.Description>Anyone can read it there. Kiln sends exactly this and keeps no copy.</Dialog.Description>
        <ReportPreview title={title} body={body} />
        {off && <p className="small" role="status">Kiln can&apos;t send reports from here right now, so GitHub&apos;s form opens with this filled in. It needs a GitHub account.</p>}
        {cut}
        <div className="report-foot">
          {off
            ? <a className="btn ember" href={github} target="_blank" rel="noreferrer">Open it on GitHub</a>
            : <button type="button" className="btn ember" disabled={stage === 'sending' || !access} onClick={() => void go()}>{stage === 'sending' ? 'Sending…' : 'Send report'}</button>}
          <button type="button" className="link" disabled={stage === 'sending'} onClick={() => { setStage('form'); }}>Edit report</button>
          {stage === 'preview' && <CopyReport title={title} body={body} />}
          {!off && <a className="link" href={github} target="_blank" rel="noreferrer">Open it on GitHub instead</a>}
        </div>
      </>
    );
  }
  return (
    <>
      <Dialog.Title asChild><h3>Report a problem</h3></Dialog.Title>
      <Dialog.Description>Something not working, or not clear? Tell us here. Your report goes on GitHub in public, so leave out anything private.</Dialog.Description>
      <form className="report-form" onSubmit={(e) => { e.preventDefault(); preview(); }} noValidate>
        <Field label="What happened" error={shown.what}>{(id) => <textarea id={id} className="input" data-first rows={4} value={f.what} onChange={set('what')} maxLength={4000} placeholder="What you did, what you expected, and what you saw instead" />}</Field>
        <Field label="Steps to reproduce, if you know them" error={shown.steps}>{(id) => <textarea id={id} className="input" rows={3} value={f.steps} onChange={set('steps')} maxLength={4000} />}</Field>
        <fieldset>
          <legend>What Kiln read</legend>
          <div className="fields">
            <Field label="Where in Kiln" error={shown.where}>{(id) => <input id={id} className="input" value={f.where} onChange={set('where')} maxLength={120} autoComplete="off" />}</Field>
            <Field label="Browser" error={shown.browser}>{(id) => <input id={id} className="input" value={f.browser} onChange={set('browser')} maxLength={80} autoComplete="off" />}</Field>
          </div>
        </fieldset>
        {prefill.available && (
          <label className="report-diagnostic">
            <input type="checkbox" checked={!!f.diagnostic} onChange={(e) => {
              const diagnostic = e.target.checked ? prefill.available : undefined;
              setF((current) => ({ ...current, diagnostic }));
            }} />
            <span>Include a diagnostic summary<span className="small">{DIAGNOSTICS[prefill.available]}</span></span>
          </label>
        )}
        <GithubField value={f.github} onChange={set('github')} error={shown.github} />
        {/* for bots only: hidden from people and screen readers, and never autofilled */}
        <div className="report-trap" aria-hidden="true">
          <label>Leave this empty<input name="kiln_leave_empty" tabIndex={-1} autoComplete="off" value={honeypot} onChange={(e) => { setHoneypot(e.target.value); }} /></label>
        </div>
        {cut}
        <div className="report-foot">
          <button type="submit" className="btn ember">Preview</button>
          <a className="link" href={github} target="_blank" rel="noreferrer">Open it on GitHub instead</a>
          <Dialog.Close className="link">Not now</Dialog.Close>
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
  const [demo] = useState(() => (demos ? problemDemo() : undefined));
  // read as it opens, not at each render: where Kiln is then, and the browser (known only in the browser)
  const read = (): Snapshot => ({ where: where(), browser: browser(), what, available: diagnostic });
  const [prefill, setPrefill] = useState<Snapshot>(() => (demo ? read() : {}));
  const [open, setOpen] = useState(!!demo);
  return (
    <Dialog.Root open={open} onOpenChange={(o) => { if (o) setPrefill(read()); setOpen(o); }}>
      <Dialog.Trigger className="link report-problem">{label ?? <><Flag />Report a problem</>}</Dialog.Trigger>
      <Dialog.Portal>
        <Dialog.Overlay className="overlay" />
        <Dialog.Content className="sheet report" onOpenAutoFocus={(e) => {
          const first = (e.currentTarget as HTMLElement | null)?.querySelector<HTMLElement>('[data-first]');
          if (first) { e.preventDefault(); first.focus(); }
        }}>
          {open && <ProblemSheet prefill={prefill} transport={transport ?? demo?.transport ?? routeTransport} start={demo?.stage} fill={demo?.fill} />}
        </Dialog.Content>
      </Dialog.Portal>
    </Dialog.Root>
  );
}
