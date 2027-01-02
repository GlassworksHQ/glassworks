// The same report in GitHub's own form, for anyone who'd rather, and the way on when Gather can't be reached. It opens
// filled in and is public, so the contact never goes along: the person sees it there before anything is posted.
import { FRAMES } from '@glassworks/frames/catalog';
import { diagnosisReport, type Diagnosis } from '../wizard/diagnosis';
import type { DeviceFacts } from './handoff';
import { problemGithubForm, problemPrefilled } from './problem';
import { EMPTY, githubForm } from './report';
import type { Subject } from './ReportForm';

const defined = <T extends object>(o: T) => Object.fromEntries(Object.entries(o).filter(([, v]) => v !== undefined)) as { [K in keyof T]?: NonNullable<T[K]> };

export function githubFor(subject: Subject, { note, works, device }: { note: string; works?: boolean; device: DeviceFacts }) {
  const { frame, asks, about, screen, where, browser, summary } = subject;
  if (asks) {
    const { abi, flow, stage } = subject.device ?? {};
    const fields = { ...EMPTY, ...defined({ model: device.model ?? FRAMES.find((f) => f.id === frame)?.name, android: device.android, osKind: device.os, customOs: device.rom, abi, flow, step: stage, appVersion: device.app, clarity: device.clarity }) };
    return githubForm({ ...fields, ...(works === false ? { didnt: note } : { worked: note }) });
  }
  const known = about && diagnosisReport(frame, about as Diagnosis, screen).body;
  return problemGithubForm({ ...problemPrefilled({ where, browser, what: [note, known].filter(Boolean).join('\n\n') }), ...(summary ? { diagnostic: summary } : {}) });
}
