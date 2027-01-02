// The same report in GitHub's own form, for anyone who'd rather, and the only way from a page that has no Gather. It opens
// filled in and is public, so the contact and log lines never go along. The person sees what does on a page of its own first
// (ReportForm.tsx), read from the address that opens, so the two can't differ.
import { FRAMES } from '@glassworks/frames/catalog';
import { diagnosisReport, type Diagnosis } from '../wizard/diagnosis';
import type { FormText } from './CopyReport';
import { foundText, type DeviceFacts } from './handoff';
import { PROBLEM_FORM_LABELS, problemGithubForm, problemPrefilled } from './problem';
import { EMPTY, FORM_LABELS, githubForm } from './report';
import type { Subject } from './ReportForm';

const defined = <T extends object>(o: T) => Object.fromEntries(Object.entries(o).filter(([, v]) => v !== undefined)) as { [K in keyof T]?: NonNullable<T[K]> };

const LABELS: ReadonlyMap<string, string> = new Map(Object.entries({ ...FORM_LABELS, ...PROBLEM_FORM_LABELS }));
/** All that GitHub's form opens with, from its address [url]. */
function filledIn(url: string): FormText {
  const filled = new URL(url).searchParams;
  const fields = [...filled].filter(([id]) => id !== 'title' && id !== 'template');
  return { title: filled.get('title') ?? '', fields: fields.map(([id, text]) => [LABELS.get(id) ?? id, text]) };
}

/** `url`: GitHub's form, filled in; `shown`: all that is in it. `cut`: an answer didn't fit, and `full` has the whole of it. */
export function githubFor(subject: Subject, answers: Parameters<typeof formFor>[1]) {
  const { url, cut } = formFor(subject, answers);
  const { title, fields } = filledIn(formFor(subject, answers, Infinity).url);
  return { url, cut, shown: filledIn(url), full: { title, body: fields.map(([label, text]) => `${label}:\n${text}`).join('\n\n') } };
}

function formFor(subject: Subject, { note, works, device }: { note: string; works?: boolean; device: DeviceFacts }, max?: number) {
  const { frame, asks, about, found, screen, where, browser, summary } = subject;
  if (asks) {
    const { abi, flow, stage } = subject.device ?? {};
    const fields = { ...EMPTY, ...defined({ model: device.model ?? FRAMES.find((f) => f.id === frame)?.name, android: device.android, osKind: device.os, customOs: device.os === 'custom' ? device.rom : undefined, abi, flow, step: stage, appVersion: device.app, clarity: device.clarity }) };
    return githubForm({ ...fields, ...(works === false ? { didnt: note } : { worked: note }) }, max);
  }
  const known = about && diagnosisReport(frame, about as Diagnosis, screen).body;
  return problemGithubForm({ ...problemPrefilled({ where, browser, what: [note, foundText(found), known].filter(Boolean).join('\n\n') }), ...(summary ? { diagnostic: summary } : {}) }, max);
}
