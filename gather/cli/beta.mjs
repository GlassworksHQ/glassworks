import { isMilestone, states } from '../../kiln/apps/kiln/src/report/progress-rules.mjs';

// Kiln's local "Record test" text. Check the frame, keep only fixed outcomes, never the heading,
// build id, localized step names, elapsed times, filenames or raw log lines.
export function trialAnswers(text, frame) {
  const [, target, revision, blank, ...events] = text.trimEnd().split(/\r?\n/);
  if (
    !frame ||
    target !== frame ||
    !/^[0-9a-f]{40}$/.test(revision) ||
    blank !== '' ||
    !events.length ||
    events.length > 200
  )
    throw Error();
  let last = 'Unknown';
  const lines = [];
  for (const event of events) {
    if (!/^\d{1,8}s  /.test(event) || event.length > 240) throw Error();
    const line = event.slice(event.indexOf('  ') + 2);
    if (isMilestone(line)) lines.push(line);
    else {
      const parts = line.split(' · ');
      last = parts.length >= 2 && states.includes(parts.at(-1)) ? parts.at(-1) : 'Unknown';
    }
  }
  const status = (found) => (found ? 'Reported' : 'Not recorded');
  return {
    'trial-stage': last,
    'trial-read': status(lines.includes('boot read twice, hashes match')),
    'trial-write': status(lines.some((line) => line.endsWith(' flashed and verified'))),
    'trial-undo': status(lines.some((line) => line.endsWith(' restored and verified'))),
  };
}
