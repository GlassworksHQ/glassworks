import { redact } from '../../tools/remote-bench/policy.mjs';
import { confidence, readEvidence, needsReview } from '../checks/evidence.mjs';
import { scriptFile } from '../checks/new-device.mjs';

export function clean(text) {
  return redact(text).replace(/[\w.+-]+@[\w.-]+\.[a-z]{2,}/gi, '[email removed]');
}

// Keep imported text inert in Markdown, including in fenced code and in a docs renderer.
function plain(value) {
  return clean(value)
    .replace(/[<>\x60{}|\\~]/g, ' ')
    .replace(/[\[\]*!#]/g, '');
}

function observedCommand(check, key) {
  if (check.reads) return check.reads.find(([name]) => name === key)?.[1];
  if (check.tool !== 'adb') return;
  return check.commands[['Setup complete', 'Android API'].includes(key) ? 0 : 1];
}

function commands({ check, source, rows }) {
  if (source !== 'CLI' && source !== 'Browser') return [];
  const result = [];
  for (const [key] of rows) {
    if (['ADB', 'Note'].includes(key)) continue;
    const cmd = observedCommand(check, key);
    if (cmd) result.push('adb shell ' + cmd);
    if (key === 'Fastboot protocol') result.push('fastboot getvar version');
    if (key === 'Fastboot slots') result.push('fastboot getvar slot-count');
    if (key === 'Rockchip type') result.push('rkdeveloptool rci');
    if (key === 'Storage') result.push('rkdeveloptool rfi');
    if (key === 'Allwinner chip type') result.push('sunxi-fel ver');
  }
  return result;
}

export function research(texts) {
  const attempts = texts.map(readEvidence);
  const names = new Set(attempts.map((a) => a.check.name));
  if (!attempts.length || names.size !== 1) throw Error();
  if (clean(attempts[0].check.name) !== attempts[0].check.name) throw Error();
  const device = plain(attempts[0].check.name);
  const state = new Set();
  const missing = new Set();
  const attention = new Set();
  const outcome = new Map();
  const handback = new Set([
    'Way back',
    'Stock copy coverage',
    'Stock file comparison',
    'Recovery outcome',
    'Settings on return',
    'Temporary apps',
    'Physical checks',
    'Radio on return',
    'Final device state',
  ]);
  const lines = [];
  for (const [index, attempt] of attempts.entries()) {
    const { check, date, source, rows } = attempt;
    lines.push(
      index + 1 + '. **' + source + ' · ' + check.id + '** (' + date + ')',
      '',
      '   ~~~text',
      '   ' + JSON.stringify(scriptFile(check)),
    );
    const reads = commands(attempt);
    if (reads.length) lines.push('   Planned reads (a connection can end early)', ...reads.map((cmd) => '   $ ' + cmd));
    for (const row of rows) {
      const [key, value] = row;
      if (key === 'Note') continue; // free text stays with the reviewer
      const level = confidence(source, row);
      state.add(level);
      if (level === 'untested') missing.add(key);
      if (needsReview(row)) attention.add(key);
      if (handback.has(key)) outcome.set(key, plain(value));
      lines.push('   ' + level + ' | ' + key + ' — ' + plain(value));
    }
    lines.push('   ~~~', '');
  }
  const level = state.has('verified') ? 'verified' : state.has('read') ? 'read' : 'untested';
  const date = attempts.at(-1).date;
  return [
    '---',
    'topic: hardware',
    'evidence: ' + level,
    '---',
    '',
    '# ' + device + ' bring-up',
    '',
    '**Status (' +
      date +
      '): untested.** Confirm the overall outcome, revision, firmware and tool versions before publishing. The observations below have individual confidence levels.',
    '',
    '## Question',
    '',
    'Which capabilities and recovery steps have evidence for this revision?',
    '',
    '## How we got here',
    '',
    'Record the starting state, constraints and why each pass was chosen.',
    '',
    '## What we tried',
    '',
    'Confidence applies to individual results. Verify the source of each report. A saved capture or an owner answer counts as read. Missing or inconclusive checks stay untested.',
    '',
    ...lines,
    '## Result',
    '',
    attention.size
      ? 'Review these outcomes before proceeding — ' + [...attention].join(', ') + '.'
      : 'Record what the observations establish. A completed check alone cannot establish that the panel is ready.',
    '',
    '## How to reproduce',
    '',
    'Save the JSON line from each pass as a separate script. Review it with \x60node gather/cli.mjs plan script.json\x60. Use only an already available connection. Device reads leave storage alone. Record any separately approved Kiln changes and how they were undone.',
    '',
    '## Recovery and handback',
    '',
    ...(outcome.size
      ? [...outcome].map(([key, value]) => '- ' + key + ' — ' + value)
      : ['Recovery and handback have no recorded observations.']),
    '',
    'Confirm the last reported state with the owner. Never infer a successful recovery from matching stock files.',
    '',
    '## Open questions',
    '',
    missing.size
      ? 'Unconfirmed in at least one pass — ' + [...missing].join(', ') + '.'
      : 'Record the next test or why work stopped.',
    'Review for private details before sharing. Omitted answers and free-form notes are excluded.',
  ].join('\n');
}
