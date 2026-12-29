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

function isBench(data) {
  return Boolean(
    data &&
      typeof data === 'object' &&
      !Array.isArray(data) &&
      data.version === 'gather-bench-v1' &&
      typeof data.device === 'string' &&
      Array.isArray(data.backups) &&
      Array.isArray(data.entries),
  );
}

function parseInput(text) {
  const parsed = JSON.parse(text);
  if (isBench(parsed)) return { kind: 'bench', session: parsed };
  return { kind: 'evidence', attempt: readEvidence(text) };
}

function renderEvidenceAttempt(index, attempt, { state, missing, attention, outcome, handback }) {
  const { check, date, source, rows } = attempt;
  const lines = [
    index + '. **' + source + ' · ' + check.id + '** (' + date + ')',
    '',
    '   ~~~text',
    '   ' + JSON.stringify(scriptFile(check)),
  ];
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
  return lines;
}

function renderBenchEntry(index, entry, { state, missing, attention, outcome }) {
  const date = String(entry.at ?? '').slice(0, 10) || 'unknown-date';
  const level = ['verified', 'read', 'untested'].includes(entry.confidence) ? entry.confidence : 'untested';
  state.add(level);
  if (entry.status !== 'ok') attention.add(plain(entry.title || entry.kind));
  if (level === 'untested') missing.add(plain(entry.title || entry.kind));

  const lines = [
    index +
      '. **Bench · ' +
      plain(entry.title || entry.kind) +
      '** (' +
      date +
      ', ' +
      plain(entry.impact || 'read-only') +
      ', ' +
      level +
      ')',
    '',
    '   ~~~text',
  ];
  if (entry.transport) lines.push('   transport: ' + plain(entry.transport));
  if (entry.kind === 'backup') {
    const summary = entry.status === 'ok'
      ? 'Verified read-twice (' + entry.size + ' bytes, id ' + plain(entry.backupId) + ')'
      : 'Failed — ' + plain(entry.error || 'mismatch');
    lines.push('   target: ' + plain(entry.target), '   backup: ' + summary);
    outcome.set('Stock backup (' + plain(entry.target) + ')', summary);
  } else if (entry.kind === 'write' || entry.kind === 'restore') {
    const label = entry.kind === 'restore' ? 'Undo restore' : 'Storage write';
    lines.push(
      '   target: ' + plain(entry.target) + ' (backup ' + plain(entry.backupId) + ', ' + entry.size + ' bytes)',
      '   write: ' + (entry.writeOk ? 'completed' : 'failed'),
      '   read-back: ' + (entry.readBackMatched ? 'matched' : 'failed'),
    );
    if (entry.error) lines.push('   error (' + plain(entry.failurePhase || 'unknown') + '): ' + plain(entry.error));
    outcome.set(
      label + ' (' + plain(entry.target) + ')',
      entry.readBackMatched ? 'Write completed and read-back matched' : 'Write ' + (entry.writeOk ? 'completed' : 'failed') + ', read-back did not match',
    );
  } else if (entry.kind === 'ram-boot') {
    lines.push('   ram-boot: ' + plain(entry.status) + ' (' + entry.size + ' bytes)');
    if (entry.output) lines.push('   output: ' + plain(entry.output).replace(/\r?\n/g, ' | '));
  } else if (entry.kind === 'pull') {
    lines.push(
      '   pull: ' + plain(entry.target) + ' — ' + (entry.status === 'ok' ? entry.size + ' bytes' : plain(entry.error || 'failed')),
    );
  } else if (Array.isArray(entry.results)) {
    for (const r of entry.results) {
      lines.push('   $ ' + plain(r.command));
      const preview = plain(r.output || (r.ok ? 'ok' : 'failed'))
        .split(/\r?\n/)
        .slice(0, 12)
        .map((line) => '   ' + (r.ok ? 'ok' : 'failed') + ' | ' + line);
      lines.push(...preview);
    }
  }
  lines.push('   ~~~', '');
  return lines;
}

export function research(texts) {
  const inputs = texts.map(parseInput);
  if (!inputs.length) throw Error();
  const names = new Set(inputs.map((item) => (item.kind === 'bench' ? item.session.device : item.attempt.check.name)));
  if (names.size !== 1) throw Error();
  const rawName = [...names][0];
  if (clean(rawName) !== rawName) throw Error();
  const device = plain(rawName);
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
  let count = 0;
  let lastDate = '';
  let hasBench = false;

  for (const item of inputs) {
    if (item.kind === 'evidence') {
      count += 1;
      lastDate = item.attempt.date;
      lines.push(...renderEvidenceAttempt(count, item.attempt, { state, missing, attention, outcome, handback }));
    } else {
      hasBench = true;
      lastDate = String(item.session.updated || item.session.created || '').slice(0, 10) || lastDate;
      for (const entry of item.session.entries) {
        count += 1;
        if (entry.kind === 'check' && entry.evidence) {
          const attempt = readEvidence(JSON.stringify(entry.evidence));
          lines.push(...renderEvidenceAttempt(count, attempt, { state, missing, attention, outcome, handback }));
        } else {
          lines.push(...renderBenchEntry(count, entry, { state, missing, attention, outcome }));
        }
      }
    }
  }

  const level = state.has('verified') ? 'verified' : state.has('read') ? 'read' : 'untested';
  const date = lastDate || new Date().toISOString().slice(0, 10);
  const reproduceText = hasBench
    ? 'Review each step with `node gather/cli.mjs plan` or `node gather/cli.mjs steps`. Every storage write requires a verified read-twice backup in the same session and immediate read-back verification. Keep backups and local bench sessions outside Git.'
    : 'Save the JSON line from each pass as a separate script. Review it with `node gather/cli.mjs plan script.json`. Use only an already available connection. Device reads leave storage alone. Record any separately approved Kiln changes and how they were undone.';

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
    reproduceText,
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
