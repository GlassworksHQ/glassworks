// The panel has no report route. Keep this form independent of hosted transports and the
// panel session, including its pairing, network and Home Assistant fields.
import * as Collapsible from '@radix-ui/react-collapsible';
import { useState } from 'react';
import { CopyReport, ReportPreview } from '../report/CopyReport';
import { PROBLEM_TEMPLATE } from '../report/problem';
import { escapeMarkdown, REPO, textBlock } from '../report/report';
import '../report/report.css';

// The panel's URL and the report both stay out of the link.
const BUG_FORM = `https://github.com/${REPO}/issues/new?template=${PROBLEM_TEMPLATE}`;

function LocalForm({ step }: { step: string }) {
  const [where] = useState(step);
  const [what, setWhat] = useState('');
  const [preview, setPreview] = useState(false);
  // Pairing codes are short enough to pass the general report scrubber.
  const cleaned = textBlock(what).replace(/\b\d{3}[ -]?\d{3}\b/g, '(removed)');
  if (preview) {
    const report = { title: `Glassworks panel setup · ${where}`, body: escapeMarkdown(cleaned) };
    return (
      <>
        <p className="small">Copy your report, then paste it into “What happened” on GitHub when you’re online. Submitted issues are public.</p>
        <ReportPreview {...report} />
        <div className="report-foot">
          <CopyReport {...report} primary />
          <a className="link" href={BUG_FORM} target="_blank" rel="noopener noreferrer">Open GitHub bug form</a>
          <button type="button" className="link" onClick={() => { setPreview(false); }}>Edit report</button>
        </div>
      </>
    );
  }
  return (
    <form className="report-form" onSubmit={(e) => { e.preventDefault(); if (cleaned) setPreview(true); }}>
      <p className="small">Your report stays on this device until you share it. GitHub issues are public, so leave out private details.</p>
      <label className="field">
        <span>What happened</span>
        <textarea className="input" rows={4} maxLength={4000} value={what} onChange={(e) => { setWhat(e.target.value); }} />
      </label>
      <div className="report-foot">
        <button className="btn ember" type="submit" disabled={!cleaned}>Preview</button>
      </div>
    </form>
  );
}

export function LocalReport({ step }: { step: string }) {
  const [open, setOpen] = useState(false);
  return (
    <Collapsible.Root open={open} onOpenChange={setOpen}>
      <div className="report-under">
        <Collapsible.Trigger className="link report-problem">{open ? 'Close report' : 'Report a problem'}</Collapsible.Trigger>
      </div>
      <Collapsible.Content className="local-report">
        <LocalForm step={step} />
      </Collapsible.Content>
    </Collapsible.Root>
  );
}
