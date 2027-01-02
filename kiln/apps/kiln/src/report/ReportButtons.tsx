'use client';
// Where the one report form (ReportForm.tsx) opens from when nothing stopped: "Report a problem" on every step, and
// "Tell us how it goes" where an install finished or a device is new.
import { useState, type ReactNode } from 'react';
import { INSTALLERS, FRAMES } from '@glassworks/frames/catalog';
import { noFrame } from '../../../../../gather/worker/public/kiln-report.mjs';
import { frameSegment } from '../basePath';
import { useKilnT } from '../i18n/kiln';
import { reportDemo } from './demo';
import type { Diagnostic } from './diagnostics';
import type { DeviceFacts } from './handoff';
import { ReportTrigger } from './ReportForm';
import { stopHere } from './stopHere';

/** The frame this page installs, by its address, or none before one is chosen. */
export function frameHere(path = typeof location === 'undefined' ? '' : location.pathname): string {
  const at = '/' + frameSegment(path);
  return FRAMES.find((f) => f.kiln === at && Object.hasOwn(INSTALLERS, f.id))?.id ?? noFrame;
}

const Flag = () => (
  <svg className="flag-glyph" viewBox="0 0 24 24" width="15" height="15" fill="none" stroke="currentColor" strokeWidth={1.6} strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
    <path d="M5 21V4M5 4h11l-2 4 2 4H5" />
  </svg>
);

/**
 * "Report a problem" as a quiet link, and the form it opens: about the stop on this screen if there is one. `where`: what
 * the page says of where Kiln is, read when the form opens (whereLine). `what`: a stop this button is about by itself, in
 * words. In a demo build, `&problem=form|preview` opens it at that stage; `demos` false: this one doesn't (the Shell's
 * second place for it, so a demo opens one form).
 */
export function ReportProblem({ where, browser, demos = true, diagnostic, what, label }: {
  where: () => string;
  browser: () => string;
  demos?: boolean;
  diagnostic?: Diagnostic;
  what?: string;
  label?: string;
}) {
  const t = useKilnT();
  const [demo] = useState(() => (demos ? reportDemo('problem') : undefined));
  return (
    <ReportTrigger className="link report-problem" start={demo?.start} subject={() => ({
      ...((!what && stopHere()) || { frame: frameHere(), summary: diagnostic, note: what ?? demo?.note }),
      where: where(),
      browser: browser(),
    })}>
      {label ?? <><Flag />{t('problem.title')}</>}
    </ReportTrigger>
  );
}

/** "Tell us how it goes" as a link. `device`: what Kiln read. In a demo build, `&report=form|preview` opens it at that stage. */
export function ReportResult({ frame, device, children }: { frame: string; device: DeviceFacts; children?: ReactNode }) {
  const t = useKilnT();
  const [demo] = useState(() => reportDemo('report'));
  return (
    <ReportTrigger className="link" start={demo?.start} subject={() => ({ frame, device, asks: true, worked: demo && true, note: demo?.note })}>
      {children ?? t('report.button')}
    </ReportTrigger>
  );
}
