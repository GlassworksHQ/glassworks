// The panel has no report route. Keep this form independent of hosted transports and the
// panel session, including its pairing, network and Home Assistant fields.
import { useSetupT } from '../i18n/setup';
import * as Collapsible from '@radix-ui/react-collapsible';
import { useState } from 'react';
import { CopyReport, ReportPreview } from '../report/CopyReport';
import { PROBLEM_TEMPLATE, escapeMarkdown, REPO, textBlock } from '../report/report';
import '../report/report.css';

// The panel's URL and the report both stay out of the link.
const BUG_FORM = `https://github.com/${REPO}/issues/new?template=${PROBLEM_TEMPLATE}`;

function LocalForm({ step }: { step: string }) {
  const t = useSetupT();
  const [where] = useState(step);
  const [what, setWhat] = useState('');
  const [preview, setPreview] = useState(false);
  // Pairing codes are short enough to pass the general report scrubber.
  const cleaned = textBlock(what).replace(/\b\d{3}[ -]?\d{3}\b/g, '(removed)');
  if (preview) {
    const report = { title: t('lan.report.title', { where }), body: escapeMarkdown(cleaned) };
    return (
      <>
        <p className="small">{t('lan.report.copy')}</p>
        <ReportPreview {...report} />
        <div className="report-foot">
          <CopyReport {...report} primary />
          <a className="link" href={BUG_FORM} target="_blank" rel="noopener noreferrer">{t('lan.report.github')}</a>
          <button type="button" className="link" onClick={() => { setPreview(false); }}>{t('lan.report.edit')}</button>
        </div>
      </>
    );
  }
  return (
    <form className="report-form" onSubmit={(e) => { e.preventDefault(); if (cleaned) setPreview(true); }}>
      <p className="small">{t('lan.report.private')}</p>
      <label className="field">
        <span>{t('lan.report.what')}</span>
        <textarea className="input" rows={4} maxLength={4000} value={what} onChange={(e) => { setWhat(e.target.value); }} />
      </label>
      <div className="report-foot">
        <button className="btn ember" type="submit" disabled={!cleaned}>{t('lan.report.preview')}</button>
      </div>
    </form>
  );
}

export function LocalReport({ step }: { step: string }) {
  const t = useSetupT();
  const [open, setOpen] = useState(false);
  return (
    <Collapsible.Root open={open} onOpenChange={setOpen}>
      <div className="report-under">
        <Collapsible.Trigger className="link report-problem">{open ? t('lan.report.close') : t('lan.report.open')}</Collapsible.Trigger>
      </div>
      <Collapsible.Content className="local-report">
        <LocalForm step={step} />
      </Collapsible.Content>
    </Collapsible.Root>
  );
}
